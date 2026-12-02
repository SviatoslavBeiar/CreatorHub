import { messageFor } from '@/features/auth/auth-fields';
import { ApiError } from '@/shared/api/problem-details';

export function profileErrorMessage(error: unknown) {
  if (error instanceof ApiError) {
    if (error.problem?.code === 'invalid_current_password')
      return messageFor(error);
    if (error.status === 413)
      return 'This file is larger than the upload limit.';
    if (error.problem?.errors?.length) {
      return error.problem.errors.map((issue) => issue.message).join(' ');
    }
    if (error.status >= 400 && error.status < 500 && error.problem?.detail) {
      return error.problem.detail;
    }
  }
  return messageFor(error);
}
