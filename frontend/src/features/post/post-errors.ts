import { ApiError } from '@/shared/api/problem-details';

export function isConcealedPost(error: unknown) {
  return error instanceof ApiError && error.status === 404;
}

export function postError(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 401) return 'Sign in again to continue.';
    if (error.status === 403) return 'You do not have access to this action.';
    if (error.status === 404)
      return 'This post or creator page is unavailable.';
    if (error.status === 413)
      return 'This draft is too large. Shorten it and try again.';
    if (error.problem?.detail && [400, 409].includes(error.status))
      return error.problem.detail;
  }
  return 'We could not load or save your post. Try again.';
}
