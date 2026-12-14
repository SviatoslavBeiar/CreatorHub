import { useState } from 'react';

import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { isUuid } from '@/shared/api/response-values';

import { caseActionLabels, moderationCaseError } from './case-presentation';
import type { CaseAction, CaseCommand } from './cases-api';

const descriptions: Record<CaseAction, string> = {
  ASSIGN: 'Assign a reviewer for this case.',
  RESOLVE: 'Record a completed review.',
  DISMISS: 'Close this case without action.',
  HIDE: 'Resolve the case and restrict access to the reported content.',
  RESTORE: 'Remove the platform restriction from the reported content.',
};

export function CaseActionDialog({
  action,
  admin,
  dismiss,
  apply,
}: {
  action: CaseAction;
  admin: boolean;
  dismiss: () => void;
  apply: (command: CaseCommand) => Promise<void>;
}) {
  const [text, setText] = useState('');
  const value = text.trim();
  const assign = action === 'ASSIGN';

  return (
    <ConfirmationDialog
      title={caseActionLabels[action]}
      description={descriptions[action]}
      confirmLabel={
        assign && !value ? 'Assign to me' : caseActionLabels[action]
      }
      confirmDisabled={
        assign
          ? Boolean(value && !isUuid(value))
          : value.length < 10 || value.length > 500
      }
      dismiss={dismiss}
      formatFailure={moderationCaseError}
      action={() =>
        apply(
          action === 'ASSIGN'
            ? { kind: 'ASSIGN', assigneeId: value || undefined }
            : { kind: action, reason: value },
        )
      }
    >
      {assign ? (
        admin && (
          <label className="staff-field">
            Staff account ID (optional)
            <input
              value={text}
              maxLength={36}
              onChange={(event) => setText(event.currentTarget.value)}
            />
            <span className="field-hint">
              Leave empty to assign the case to yourself.
            </span>
          </label>
        )
      ) : (
        <label className="staff-field">
          Decision reason
          <textarea
            value={text}
            rows={4}
            maxLength={500}
            required
            onChange={(event) => setText(event.currentTarget.value)}
          />
          <span className="field-hint">Enter 10 to 500 characters.</span>
        </label>
      )}
    </ConfirmationDialog>
  );
}
