import { useId, useState } from 'react';

import { ConfirmationDialog } from '@/components/confirmation-dialog';
import type { GlobalRole } from '@/features/auth/auth-api';
import type { Workspace } from '@/features/auth/workspace-access';

import type { RestrictionRequest, UserDetail } from './admin-api';
import { toLocalDateTime } from './filter-params';
import { staffErrorMessage } from './staff-errors';

export function RoleDialog({
  account,
  save,
  dismiss,
}: {
  account: UserDetail;
  save: (roles: GlobalRole[]) => Promise<void>;
  dismiss: () => void;
}) {
  const [roles, setRoles] = useState(account.roles);
  return (
    <ConfirmationDialog
      title="Edit assigned roles"
      description={`Changing ${account.displayName}’s roles signs them out on all devices.`}
      confirmLabel="Save roles"
      action={() => save(roles)}
      dismiss={dismiss}
      formatFailure={staffErrorMessage}
    >
      <fieldset className="staff-role-options">
        <legend>Assigned roles</legend>
        <label>
          <input type="checkbox" checked disabled /> USER
        </label>
        {account.roles.includes('CREATOR') && (
          <label>
            <input type="checkbox" checked disabled /> CREATOR
          </label>
        )}
        {(['MODERATOR', 'ADMIN'] as const).map((role) => (
          <label key={role}>
            <input
              type="checkbox"
              checked={roles.includes(role)}
              onChange={(event) => {
                const checked = event.currentTarget.checked;
                setRoles((selected) =>
                  checked
                    ? [...selected, role]
                    : selected.filter((item) => item !== role),
                );
              }}
            />
            {role}
          </label>
        ))}
      </fieldset>
    </ConfirmationDialog>
  );
}

type RestrictionAction = RestrictionRequest['action'];

const actionLabels: Record<RestrictionAction, string> = {
  suspend: 'Suspend account',
  ban: 'Ban account',
  restore: 'Restore account',
};

const actionDescriptions: Record<RestrictionAction, string> = {
  suspend:
    'This will end all active sessions and block sign-in until the suspension expires.',
  ban: 'This will end all active sessions and block sign-in until an administrator restores access.',
  restore:
    'This will let the account sign in again. Previously revoked sessions stay signed out.',
};

class RestrictionInputError extends Error {}

export function RestrictionDialog({
  action,
  workspace,
  apply,
  dismiss,
}: {
  action: RestrictionAction;
  workspace: Workspace;
  apply: (request: RestrictionRequest) => Promise<void>;
  dismiss: () => void;
}) {
  const [reason, setReason] = useState('');
  const [expiry, setExpiry] = useState(() =>
    toLocalDateTime(new Date(Date.now() + 86_400_000).toISOString()),
  );
  const hintId = useId();
  const reasonId = useId();
  const expiryId = useId();
  const maxDays = workspace === 'admin' ? 90 : 7;

  async function submit() {
    const text = reason.trim();
    if (text.length < 10 || text.length > 500) {
      throw new RestrictionInputError(
        'Enter a reason of 10 to 500 characters.',
      );
    }
    if (action !== 'suspend') {
      await apply({ action, reason: text });
      return;
    }
    const now = Date.now();
    const ends = new Date(expiry).getTime();
    if (
      !Number.isFinite(ends) ||
      ends <= now ||
      ends > now + maxDays * 86_400_000
    ) {
      throw new RestrictionInputError(
        `Choose an expiry within the next ${maxDays} days.`,
      );
    }
    await apply({
      action,
      reason: text,
      expiresAt: new Date(ends).toISOString(),
    });
  }

  return (
    <ConfirmationDialog
      title={`${actionLabels[action]}?`}
      description={actionDescriptions[action]}
      confirmLabel={actionLabels[action]}
      action={submit}
      dismiss={dismiss}
      formatFailure={(error) =>
        error instanceof RestrictionInputError
          ? error.message
          : staffErrorMessage(error)
      }
    >
      <div className="staff-field">
        <label htmlFor={reasonId}>Reason</label>
        <textarea
          id={reasonId}
          aria-describedby={`${reasonId}-hint`}
          value={reason}
          onChange={(event) => setReason(event.currentTarget.value)}
          required
          maxLength={500}
          rows={3}
        />
        <span className="field-hint" id={`${reasonId}-hint`}>
          10 to 500 characters. Saved in the administrative record.
        </span>
      </div>
      {action === 'suspend' && (
        <div className="staff-field">
          <label htmlFor={expiryId}>Expires at</label>
          <input
            id={expiryId}
            type="datetime-local"
            value={expiry}
            onChange={(event) => setExpiry(event.currentTarget.value)}
            aria-describedby={hintId}
            required
          />
          <span id={hintId} className="field-hint">
            Your local time, up to {maxDays} days from now.
          </span>
        </div>
      )}
    </ConfirmationDialog>
  );
}
