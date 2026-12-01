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
  const headers = new Headers(options.headers);
  headers.set('Accept', `application/json, ${problemMediaType}`);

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
    throw new ApiError(response.status, problem);
  }

  if (
    response.status === 204 ||
    (response.status === 202 && !response.headers.get('content-type'))
  ) {
    return undefined;
  }
  return response.json();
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
