import { ApiError } from '@/shared/api/problem-details';

export function formatMediaBytes(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  const formatter = new Intl.NumberFormat(undefined, {
    maximumFractionDigits: 2,
  });
  if (bytes < 1024 ** 2) return `${formatter.format(bytes / 1024)} KiB`;
  if (bytes < 1024 ** 3) return `${formatter.format(bytes / 1024 ** 2)} MiB`;
  return `${formatter.format(bytes / 1024 ** 3)} GiB`;
}

export function mediaError(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 413)
      return 'This file exceeds the configured upload limit.';
    if (error.status === 415)
      return 'The file contents do not match a supported format.';
    if (error.status === 503)
      return 'Media storage is temporarily unavailable. Try again.';
    if (error.status === 404) return 'This media is unavailable.';
    if (error.problem?.detail) return error.problem.detail;
    if (error.status === 409)
      return 'This operation conflicts with the current media or storage quota.';
    return 'Could not complete the media request.';
  }
  if (error instanceof DOMException && error.name === 'AbortError')
    return 'Upload canceled.';
  if (
    error instanceof Error &&
    /^The upload (connection failed|took too long)/.test(error.message)
  )
    return error.message;
  return 'Could not complete the media request.';
}
