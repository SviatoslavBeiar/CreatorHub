import { afterEach, describe, expect, it, vi } from 'vitest';

import { ApiError } from '@/shared/api/problem-details';
import { fetchHealth } from './health-api';

describe('fetchHealth', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('uses the same-origin API and accepts the health contract', async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValue(Response.json({ status: 'UP' }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(fetchHealth(new AbortController().signal)).resolves.toBe('UP');
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/health',
      expect.objectContaining({ cache: 'no-store', mode: 'same-origin' }),
    );
    expect(
      new Headers(fetchMock.mock.calls[0]?.[1]?.headers).get('accept'),
    ).toBe('application/json, application/problem+json');
  });

  it('rejects a successful HTTP response with an invalid health payload', async () => {
    vi.stubGlobal(
      'fetch',
      vi
        .fn<typeof fetch>()
        .mockResolvedValue(Response.json({ status: 'DOWN' })),
    );

    await expect(fetchHealth(new AbortController().signal)).rejects.toThrow(
      'Unexpected health response.',
    );
  });

  it('decodes typed Problem Details and retains the actual HTTP status', async () => {
    const response = Response.json(
      {
        title: 'Bad Request',
        status: 'malformed',
        detail: 'The request could not be processed.',
        errors: [
          { field: 'email', message: 'Must be a valid email address.' },
          { field: 'password', message: 123 },
        ],
        unknownExtension: 'ignored',
      },
      {
        status: 400,
        headers: { 'Content-Type': 'application/problem+json; charset=UTF-8' },
      },
    );
    vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockResolvedValue(response));

    const request = fetchHealth(new AbortController().signal);
    await expect(request).rejects.toBeInstanceOf(ApiError);
    await expect(request).rejects.toMatchObject({
      status: 400,
      message: 'API request failed with HTTP 400.',
      problem: {
        type: 'about:blank',
        status: undefined,
        title: 'Bad Request',
        detail: 'The request could not be processed.',
        errors: [{ field: 'email', message: 'Must be a valid email address.' }],
      },
    });
  });

  it.each([
    ['text/html', '<html>Bad gateway</html>'],
    ['application/problem+json', '{malformed'],
  ])(
    'preserves proxy failure status for a %s response',
    async (contentType, body) => {
      const response = new Response(body, {
        status: 502,
        headers: { 'Content-Type': contentType },
      });
      vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockResolvedValue(response));

      await expect(
        fetchHealth(new AbortController().signal),
      ).rejects.toMatchObject({
        status: 502,
        problem: undefined,
      });
    },
  );

  it('propagates cancellation from the query to fetch', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(
      (_input, options) =>
        new Promise((_resolve, reject) => {
          const signal = options?.signal;
          if (!signal) {
            reject(new Error('Expected fetch to receive an abort signal.'));
            return;
          }

          signal.addEventListener('abort', () => reject(signal.reason), {
            once: true,
          });
        }),
    );
    vi.stubGlobal('fetch', fetchMock);

    const controller = new AbortController();
    const reason = new DOMException('Query canceled.', 'AbortError');
    const rejection = expect(fetchHealth(controller.signal)).rejects.toBe(
      reason,
    );
    controller.abort(reason);

    await rejection;
  });
});
