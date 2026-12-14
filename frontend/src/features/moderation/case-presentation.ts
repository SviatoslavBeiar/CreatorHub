import { messageFor } from '@/features/auth/auth-fields';
import { ApiError } from '@/shared/api/problem-details';

import type { CaseAction } from './cases-api';

export const caseActionLabels: Record<CaseAction, string> = {
  ASSIGN: 'Assign case',
  RESOLVE: 'Resolve case',
  DISMISS: 'Dismiss case',
  HIDE: 'Resolve and hide content',
  RESTORE: 'Restore content',
};

export function moderationCaseError(error: unknown) {
  if (error instanceof ApiError) {
    switch (error.problem?.code) {
      case 'moderation_case_not_found':
        return 'This moderation case is unavailable.';
      case 'moderation_case_conflict':
        return 'The case changed. Review its current status before trying again.';
      case 'moderation_action_unavailable':
        return 'The target is unavailable or its platform restriction has already changed.';
      case 'invalid_date_range':
        return 'Choose a valid date range.';
    }
  }
  return messageFor(error);
}
