import { apiConfig } from './config';
import {
  ApiError,
  parseProblemDetails,
  problemMediaType,
} from './problem-details';

export type UploadProgress = { sent: number; total: number };

export type UploadOptions = {
  signal: AbortSignal;
  onProgress: (progress: UploadProgress) => void;
};

const uploadTimeoutMs = 10 * 60 * 1000;

export function requestMultipartUpload(
  path: `/${string}`,
  data: FormData,
  headers: Headers,
  { signal, onProgress }: UploadOptions,
): Promise<unknown> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) {
      reject(signal.reason);
      return;
    }

    const request = new XMLHttpRequest();
    request.open('POST', `${apiConfig.basePath}${path}`);
    request.timeout = uploadTimeoutMs;
    request.responseType = 'json';
    request.setRequestHeader('Accept', `application/json, ${problemMediaType}`);
    for (const [name, value] of headers) request.setRequestHeader(name, value);

    const abort = () => request.abort();
    signal.addEventListener('abort', abort, { once: true });
    request.addEventListener(
      'loadend',
      () => signal.removeEventListener('abort', abort),
      {
        once: true,
      },
    );
    request.upload.addEventListener('progress', (event) => {
      if (event.lengthComputable)
        onProgress({ sent: event.loaded, total: event.total });
    });
    request.addEventListener('load', () => {
      const body: unknown = request.response;
      if (request.status >= 200 && request.status < 300) {
        resolve(body);
        return;
      }
      const mime = request.getResponseHeader('Content-Type')?.split(';')[0];
      reject(
        new ApiError(
          request.status,
          mime?.toLowerCase() === problemMediaType
            ? parseProblemDetails(body)
            : undefined,
        ),
      );
    });
    request.addEventListener('error', () =>
      reject(new Error('The upload connection failed. Try again.')),
    );
    request.addEventListener('timeout', () =>
      reject(new Error('The upload took too long. Try again.')),
    );
    request.addEventListener('abort', () =>
      reject(
        signal.reason ?? new DOMException('Upload canceled.', 'AbortError'),
      ),
    );
    request.send(data);
  });
}
