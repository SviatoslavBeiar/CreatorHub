import { useEffect, useId, useRef, useState, type ReactNode } from 'react';

import { Button } from './button';
import { FeedbackMessage } from './feedback-message';
import { messageFor } from '@/features/auth/auth-fields';

export function ConfirmationDialog({
  title,
  description,
  confirmLabel,
  action,
  dismiss,
  children,
  formatFailure = messageFor,
}: {
  title: string;
  description: string;
  confirmLabel: string;
  action: () => Promise<void>;
  dismiss: () => void;
  children?: ReactNode;
  formatFailure?: (error: unknown) => string;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const descriptionId = useId();
  useEffect(() => {
    const element = dialog.current;
    element?.showModal();
    return () => element?.close();
  }, []);

  async function confirm() {
    setBusy(true);
    setError('');
    try {
      await action();
      dismiss();
    } catch (failure) {
      setError(formatFailure(failure));
    } finally {
      setBusy(false);
    }
  }

  return (
    <dialog
      ref={dialog}
      className="confirmation-dialog"
      aria-label={title}
      aria-describedby={descriptionId}
      onCancel={(event) => {
        event.preventDefault();
        if (!busy) dismiss();
      }}
    >
      <h2>{title}</h2>
      <p id={descriptionId}>{description}</p>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          if (!busy) void confirm();
        }}
      >
        {children && (
          <fieldset className="dialog-fields" disabled={busy}>
            {children}
          </fieldset>
        )}
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
        <div className="button-row">
          <Button className="button-outline" disabled={busy} onClick={dismiss}>
            Cancel
          </Button>
          <Button type="submit" className="button-primary" disabled={busy}>
            {busy ? 'Please wait…' : confirmLabel}
          </Button>
        </div>
      </form>
    </dialog>
  );
}
