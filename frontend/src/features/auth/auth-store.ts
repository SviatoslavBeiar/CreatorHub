import { ApiError } from '@/shared/api/problem-details';

import * as api from './auth-api';
import type { Account, Credentials, NewPassword, SignedIn } from './auth-api';

export type AuthState =
  | { status: 'loading' | 'unavailable' }
  | { status: 'guest'; notice?: string }
  | { status: 'authenticated'; user: Account };

function isSessionRejection(error: unknown): error is ApiError {
  return (
    error instanceof ApiError &&
    error.status === 401 &&
    (!error.problem?.code || error.problem.code === 'invalid_session')
  );
}

const sessionExpired = 'Your session expired. Sign in again.';

export function createAuthStore(clearCache: () => void) {
  let state: AuthState = { status: 'loading' };
  let accessToken: string | undefined;
  let epoch = 0;
  let refreshInFlight: Promise<void> | undefined;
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
    clearCache();
    publish(next);
  }

  function accept(result: SignedIn, newSession: boolean) {
    if (
      newSession ||
      (state.status === 'authenticated' && state.user.id !== result.user.id)
    ) {
      epoch++;
      clearCache();
    }
    accessToken = result.accessToken;
    publish({ status: 'authenticated', user: result.user });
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
      if (!isSessionRejection(error) || epoch !== started) throw error;
      if (accessToken === usedToken) await renew();
      if (epoch !== started || !accessToken) throw error;
      try {
        const result = await operation(accessToken);
        if (epoch !== started) throw new ApiError(401);
        return result;
      } catch (retryError) {
        if (isSessionRejection(retryError) && epoch === started) {
          invalidate({ status: 'guest', notice: sessionExpired });
        }
        throw retryError;
      }
    }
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
