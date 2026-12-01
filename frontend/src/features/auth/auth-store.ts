import { ApiError } from '@/shared/api/problem-details';

import * as api from './auth-api';
import type { Account, Credentials, NewPassword, SignedIn } from './auth-api';
import type { Workspace } from './workspace-access';

export type AuthState =
  | { status: 'loading' | 'unavailable' }
  | { status: 'guest'; notice?: string }
  | {
      status: 'authenticated';
      user: Account;
      deniedWorkspaces?: readonly Workspace[];
    };

function isSessionRejection(error: unknown): error is ApiError {
  return (
    error instanceof ApiError &&
    error.status === 401 &&
    (!error.problem?.code || error.problem.code === 'invalid_session')
  );
}

const sessionExpired = 'Your session expired. Sign in again.';

function sameRoles(left: Account, right: Account) {
  return (
    left.roles.length === right.roles.length &&
    left.roles.every((role) => right.roles.includes(role))
  );
}

export function createAuthStore(clearCache: () => void) {
  let state: AuthState = { status: 'loading' };
  let accessToken: string | undefined;
  let epoch = 0;
  let refreshInFlight: Promise<void> | undefined;
  let reconcileInFlight: Promise<Account> | undefined;
  let initialized = false;
  let channel: BroadcastChannel | undefined;
  const listeners = new Set<() => void>();

  function publish(next: AuthState) {
    state = next;
    for (const listener of listeners) listener();
  }

  function invalidate(next: AuthState = { status: 'guest' }) {
    epoch++;
    accessToken = undefined;
    reconcileInFlight = undefined;
    clearCache();
    publish(next);
  }

  function accept(result: SignedIn, newSession: boolean) {
    const previous = state.status === 'authenticated' ? state : undefined;
    if (newSession || (previous && previous.user.id !== result.user.id)) {
      epoch++;
      clearCache();
    }
    accessToken = result.accessToken;
    updateAccount(result.user, newSession);
  }

  function updateAccount(user: Account, newSession = false) {
    const previous = state.status === 'authenticated' ? state : undefined;
    const sameAccount = previous?.user.id === user.id;
    const sameAssignments = sameAccount && sameRoles(previous.user, user);
    if (sameAccount && !sameAssignments) {
      epoch++;
      clearCache();
    }
    publish({
      status: 'authenticated',
      user,
      deniedWorkspaces:
        sameAssignments && !newSession ? previous.deniedWorkspaces : undefined,
    });
  }

  function renew(): Promise<void> {
    if (refreshInFlight) return refreshInFlight;
    const started = epoch;
    const pending = api
      .refresh()
      .then(
        (result) => {
          if (epoch === started) accept(result, false);
        },
        (error: unknown) => {
          if (epoch !== started) return;
          if (isSessionRejection(error)) {
            invalidate({
              status: 'guest',
              notice:
                state.status === 'authenticated' ? sessionExpired : undefined,
            });
            return;
          }
          throw error;
        },
      )
      .finally(() => {
        if (refreshInFlight === pending) refreshInFlight = undefined;
      });
    refreshInFlight = pending;
    return pending;
  }

  function initialize() {
    if (initialized) return;
    initialized = true;
    if (
      typeof window !== 'undefined' &&
      typeof window.BroadcastChannel !== 'undefined'
    ) {
      channel = new window.BroadcastChannel('creatorhub-auth-state');
      channel.onmessage = ({ data }: MessageEvent<unknown>) => {
        if (data === 'signed-out') invalidate();
        if (data === 'signed-in') {
          invalidate({ status: 'loading' });
          refreshInFlight = undefined;
          restore();
        }
      };
    }
    restore();
  }

  function restore() {
    const started = epoch;
    publish({ status: 'loading' });
    void renew().catch(() => {
      if (started === epoch) publish({ status: 'unavailable' });
    });
  }

  async function authorized<T>(
    operation: (token: string) => Promise<T>,
  ): Promise<T> {
    const started = epoch;
    const usedToken = accessToken;
    if (!usedToken) throw new ApiError(401);
    try {
      const result = await operation(usedToken);
      if (epoch !== started) throw new ApiError(401);
      return result;
    } catch (error) {
      if (epoch !== started) throw new ApiError(401);
      if (!isSessionRejection(error)) throw error;
      if (accessToken === usedToken) await renew();
      if (epoch !== started || !accessToken) throw error;
      try {
        const result = await operation(accessToken);
        if (epoch !== started) throw new ApiError(401);
        return result;
      } catch (retryError) {
        if (epoch !== started) throw new ApiError(401);
        if (isSessionRejection(retryError)) {
          invalidate({ status: 'guest', notice: sessionExpired });
        }
        throw retryError;
      }
    }
  }

  function reconcile(): Promise<Account> {
    if (reconcileInFlight) return reconcileInFlight;
    const started = epoch;
    const pending = authorized(api.me)
      .then((account) => {
        if (
          epoch !== started ||
          state.status !== 'authenticated' ||
          state.user.id !== account.id
        ) {
          throw new ApiError(401);
        }
        updateAccount(account);
        return account;
      })
      .finally(() => {
        if (reconcileInFlight === pending) reconcileInFlight = undefined;
      });
    reconcileInFlight = pending;
    return pending;
  }

  function denyWorkspace(workspace: Workspace) {
    if (
      state.status !== 'authenticated' ||
      state.deniedWorkspaces?.includes(workspace)
    ) {
      return;
    }
    const deniedWorkspaces = [...(state.deniedWorkspaces ?? []), workspace];
    publish({ ...state, deniedWorkspaces });
    clearCache();
  }

  function completeSignOut(notice?: string) {
    invalidate({ status: 'guest', notice });
    channel?.postMessage('signed-out');
  }

  return {
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    snapshot: () => state,
    initialize,
    restore,
    authorized,
    reconcile,
    denyWorkspace,
    clearLocalSession: completeSignOut,
    async signIn(credentials: Credentials) {
      const started = epoch;
      const result = await api.login(credentials);
      if (epoch !== started) throw new ApiError(401);
      accept(result, true);
      channel?.postMessage('signed-in');
    },
    async signOut() {
      await api.logout();
      completeSignOut();
    },
    async signOutAll() {
      await authorized(api.logoutAll);
      completeSignOut('All sessions were signed out.');
    },
    sessions(signal?: AbortSignal) {
      return authorized((token) => api.sessions(token, signal));
    },
    async revoke(id: string, current: boolean) {
      await authorized((token) => api.revokeSession(token, id));
      if (current) completeSignOut();
    },
    async changePassword(payload: NewPassword & { currentPassword: string }) {
      try {
        await authorized((token) => api.changePassword(token, payload));
      } catch (error) {
        if (
          error instanceof ApiError &&
          error.problem?.code === 'invalid_credentials'
        ) {
          throw new ApiError(error.status, {
            ...error.problem,
            code: 'invalid_current_password',
          });
        }
        throw error;
      }
      completeSignOut('Password updated. Sign in with your new password.');
    },
  };
}

export type AuthStore = ReturnType<typeof createAuthStore>;
