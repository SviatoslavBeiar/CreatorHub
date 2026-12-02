import { profileErrorMessage } from '@/features/profile/profile-errors';
import { ApiError } from '@/shared/api/problem-details';

export function creatorErrorMessage(error: unknown) {
  const code = error instanceof ApiError ? error.problem?.code : undefined;
  switch (code) {
    case 'creator_slug_unavailable':
      return 'That creator slug is already in use. Choose another.';
    case 'creator_slug_locked':
      return 'Your creator slug is locked after first publication.';
    case 'creator_exists':
      return 'This account already has a creator page.';
    case 'creator_self_follow':
      return 'You cannot follow your own creator page.';
    case 'creator_not_ready':
      return 'Complete the publication checklist before publishing your page.';
    default:
      return profileErrorMessage(error);
  }
}
