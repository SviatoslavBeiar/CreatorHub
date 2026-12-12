import { apiConfig } from './config';
import {
  ApiError,
  parseProblemDetails,
  problemMediaType,
} from './problem-details';

export async function requestJson(
  path: `/${string}`,
  options: RequestInit = {},
): Promise<unknown> {
  const response = await request(
    path,
    `application/json, ${problemMediaType}`,
    options,
  );
  if (
    response.status === 204 ||
    (response.status === 202 && !response.headers.get('content-type'))
  ) {
    return undefined;
  }
  return response.json();
}

export async function requestImage(
  path: `/${string}`,
  options: RequestInit = {},
) {
  const response = await request(path, `image/jpeg, ${problemMediaType}`, {
    ...options,
    redirect: 'error',
  });
  if (
    response.headers.get('content-type')?.split(';')[0]?.trim() !== 'image/jpeg'
  ) {
    throw new Error('Unexpected image response.');
  }
  return response.blob();
}

export async function requestCsv(path: `/${string}`, options: RequestInit) {
  const response = await request(path, `text/csv, ${problemMediaType}`, {
    ...options,
    redirect: 'error',
  });
  if (
    response.headers
      .get('content-type')
      ?.split(';')[0]
      ?.trim()
      .toLowerCase() !== 'text/csv'
  ) {
    throw new Error('Unexpected CSV response.');
  }
  return response.blob();
}

async function request(
  path: `/${string}`,
  accept: string,
  options: RequestInit,
) {
  const headers = new Headers(options.headers);
  headers.set('Accept', accept);

  const timeout = AbortSignal.timeout(apiConfig.timeoutMs);
  const signal = options.signal
    ? AbortSignal.any([options.signal, timeout])
    : timeout;
  const response = await fetch(`${apiConfig.basePath}${path}`, {
    cache: 'no-store',
    ...options,
    mode: 'same-origin',
    credentials: 'same-origin',
    headers,
    signal,
  });

  if (!response.ok) {
    const mediaType = response.headers
      .get('content-type')
      ?.split(';')[0]
      ?.trim()
      .toLowerCase();
    const problem =
      mediaType === problemMediaType
        ? parseProblemDetails(await readProblemBody(response))
        : undefined;
    throw new ApiError(
      response.status,
      problem,
      response.headers.get('Retry-After') ?? undefined,
    );
  }

  return response;
}

async function readProblemBody(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch (error) {
    if (error instanceof SyntaxError) {
      return undefined;
    }

    throw error;
  }
}
