import { messageFor } from '@/features/auth/auth-fields';
import { ApiError } from '@/shared/api/problem-details';

export function staffErrorMessage(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 404) return 'This account could not be found.';
    if (error.status >= 400 && error.status < 500 && error.problem?.detail) {
      return error.problem.detail;
    }
  }
  return messageFor(error);
}
