import { afterEach, describe, expect, it, vi } from 'vitest';

import { refresh, register } from './auth-api';

afterEach(() => vi.unstubAllGlobals());

function csrfResponse() {
  return Response.json({ token: 'csrf-token' });
}

describe('browser authentication transport', () => {
  it('sends an initialized CSRF header on registration and accepts a bodyless 202', async () => {
    const fetch = vi
      .fn<typeof globalThis.fetch>()
      .mockResolvedValueOnce(csrfResponse())
      .mockResolvedValueOnce(new Response(null, { status: 202 }));
    vi.stubGlobal('fetch', fetch);
    await register({
      email: 'tester@example.test',
      username: 'tester',
      displayName: 'Tester',
      password: 'generated password',
      passwordConfirmation: 'generated password',
    });
    expect(fetch.mock.calls.map(([path]) => path)).toEqual([
      '/api/v1/auth/csrf',
      '/api/v1/auth/register',
    ]);
    const headers = fetch.mock.calls[1]?.[1]?.headers;
    expect(new Headers(headers).get('X-XSRF-TOKEN')).toBe('csrf-token');
    expect(new Headers(headers).get('Authorization')).toBeNull();
    expect(fetch.mock.calls[1]?.[1]?.credentials).toBe('same-origin');
  });

  it('retries a refresh that collided with a rotation once and leaves other errors to the caller', async () => {
    const fetch = vi
      .fn<typeof globalThis.fetch>()
      .mockResolvedValueOnce(csrfResponse())
      .mockResolvedValueOnce(
        Response.json(
          { code: 'refresh_in_progress' },
          {
            status: 409,
            headers: { 'Content-Type': 'application/problem+json' },
          },
        ),
      )
      .mockResolvedValueOnce(csrfResponse())
      .mockResolvedValueOnce(new Response(null, { status: 401 }));
    vi.stubGlobal('fetch', fetch);
    await expect(refresh()).rejects.toMatchObject({ status: 401 });
    expect(fetch.mock.calls.map(([path]) => path)).toEqual([
      '/api/v1/auth/csrf',
      '/api/v1/auth/refresh',
      '/api/v1/auth/csrf',
      '/api/v1/auth/refresh',
    ]);
  });
});
