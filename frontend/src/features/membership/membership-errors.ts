import { messageFor } from '@/features/auth/auth-fields';
import { ApiError } from '@/shared/api/problem-details';

export function membershipError(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 404) return 'This membership is unavailable.';
    if ([400, 409, 413].includes(error.status)) {
      const { detail, errors } = error.problem ?? {};
      return (
        errors?.map(({ message }) => message).join(' ') ||
        detail ||
        'Check the membership details and try again.'
      );
    }
  }
  return messageFor(error);
}
