import { beforeEach, describe, expect, it, vi } from 'vitest';

import { ApiError } from '@/shared/api/problem-details';
import * as api from './auth-api';
import type { SignedIn } from './auth-api';
import { createAuthStore } from './auth-store';

vi.mock('./auth-api', () => ({
  login: vi.fn(),
  refresh: vi.fn(),
  logout: vi.fn(),
  sessions: vi.fn(),
  changePassword: vi.fn(),
}));

const signedIn: SignedIn = {
  accessToken: 'first-token',
  expiresIn: 900,
  user: {
    id: 'alice',
    email: 'alice@example.test',
    username: 'alice',
    displayName: 'Alice',
    roles: ['USER'],
    accountStatus: 'ACTIVE',
    emailVerified: true,
    createdAt: '2026-01-01T10:00:00Z',
  },
};

const renewSuccess = { ...signedIn, accessToken: 'renewed-token' };
const credentials = {
  email: 'alice@example.test',
  password: 'a long passphrase',
};

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((settle) => {
    resolve = settle;
  });
  return { promise, resolve };
}

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(api.login).mockResolvedValue(signedIn);
});

describe('in-memory authentication store', () => {
  it('initializes once and preserves the loading state until the existing session is restored', async () => {
    const response = deferred<SignedIn>();
    vi.mocked(api.refresh).mockReturnValue(response.promise);
    const store = createAuthStore(vi.fn());
    store.initialize();
    store.initialize();
    expect(store.snapshot().status).toBe('loading');
    expect(api.refresh).toHaveBeenCalledTimes(1);
    response.resolve(signedIn);
    await vi.waitFor(() =>
      expect(store.snapshot()).toEqual({
        status: 'authenticated',
        user: signedIn.user,
      }),
    );
    expect(JSON.stringify(store.snapshot())).not.toContain('first-token');
  });

  it('shares one refresh between simultaneous expired requests and retries each once', async () => {
    vi.mocked(api.sessions).mockImplementation((token) =>
      token === 'first-token'
        ? Promise.reject(new ApiError(401))
        : Promise.resolve([]),
    );
    vi.mocked(api.refresh).mockResolvedValue(renewSuccess);
    const store = createAuthStore(vi.fn());
    await store.signIn(credentials);
    await expect(
      Promise.all([store.sessions(), store.sessions()]),
    ).resolves.toEqual([[], []]);
    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(vi.mocked(api.sessions).mock.calls.map(([token]) => token)).toEqual([
      'first-token',
      'first-token',
      'renewed-token',
      'renewed-token',
    ]);
  });

  it('does not refresh on HTTP 403', async () => {
    const store = createAuthStore(vi.fn());
    await store.signIn(credentials);
    vi.mocked(api.sessions).mockRejectedValue(new ApiError(403));
    await expect(store.sessions()).rejects.toMatchObject({ status: 403 });
    expect(api.refresh).not.toHaveBeenCalled();
    expect(store.snapshot().status).toBe('authenticated');
  });

  it('does not refresh when a password change fails credential validation', async () => {
    const store = createAuthStore(vi.fn());
    await store.signIn(credentials);
    vi.mocked(api.changePassword).mockRejectedValue(
      new ApiError(401, {
        type: 'about:blank',
        code: 'invalid_credentials',
      }),
    );
    await expect(
      store.changePassword({
        currentPassword: 'mistyped password',
        password: 'a fresh password',
        passwordConfirmation: 'a fresh password',
      }),
    ).rejects.toMatchObject({ problem: { code: 'invalid_current_password' } });
    expect(api.changePassword).toHaveBeenCalledTimes(1);
    expect(api.refresh).not.toHaveBeenCalled();
    expect(store.snapshot().status).toBe('authenticated');
  });

  it('clears authentication and cached data after a second HTTP 401 without retrying again', async () => {
    const clearCache = vi.fn();
    const store = createAuthStore(clearCache);
    await store.signIn(credentials);
    vi.mocked(api.sessions).mockRejectedValue(new ApiError(401));
    vi.mocked(api.refresh).mockResolvedValue(renewSuccess);
    await expect(store.sessions()).rejects.toMatchObject({ status: 401 });
    expect(api.sessions).toHaveBeenCalledTimes(2);
    expect(api.refresh).toHaveBeenCalledTimes(1);
    expect(clearCache).toHaveBeenCalledTimes(2);
    expect(store.snapshot().status).toBe('guest');
  });

  it('discards an old in-flight session result after logout clears user data', async () => {
    const clearCache = vi.fn();
    const store = createAuthStore(clearCache);
    const response = deferred<Awaited<ReturnType<typeof api.sessions>>>();
    vi.mocked(api.sessions).mockReturnValue(response.promise);
    vi.mocked(api.logout).mockResolvedValue(undefined);
    await store.signIn(credentials);
    const sessions = store.sessions();
    await store.signOut();
    response.resolve([]);
    await expect(sessions).rejects.toMatchObject({ status: 401 });
    expect(clearCache).toHaveBeenCalledTimes(2);
    expect(store.snapshot().status).toBe('guest');
  });

  it('never retries a protected call with a different account identity', async () => {
    const clearCache = vi.fn();
    const store = createAuthStore(clearCache);
    await store.signIn(credentials);
    vi.mocked(api.sessions).mockRejectedValue(new ApiError(401));
    const anotherUser = { ...signedIn.user, id: 'other-user' };
    vi.mocked(api.refresh).mockResolvedValue({
      ...renewSuccess,
      user: anotherUser,
    });
    await expect(store.sessions()).rejects.toMatchObject({ status: 401 });
    expect(api.sessions).toHaveBeenCalledTimes(1);
    expect(clearCache).toHaveBeenCalledTimes(2);
    expect(store.snapshot()).toEqual({
      status: 'authenticated',
      user: anotherUser,
    });
  });
});
