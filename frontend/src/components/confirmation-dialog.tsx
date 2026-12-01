import { useEffect, useRef, useState } from 'react';

import { Button } from './button';
import { FeedbackMessage } from './feedback-message';
import { messageFor } from '@/features/auth/auth-fields';

export function ConfirmationDialog({
  title,
  description,
  confirmLabel,
  action,
  dismiss,
}: {
  title: string;
  description: string;
  confirmLabel: string;
  action: () => Promise<void>;
  dismiss: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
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
      setError(messageFor(failure));
    } finally {
      setBusy(false);
    }
  }

  return (
    <dialog
      ref={dialog}
      className="confirmation-dialog"
      aria-label={title}
      onCancel={(event) => {
        event.preventDefault();
        if (!busy) dismiss();
      }}
    >
      <h2>{title}</h2>
      <p>{description}</p>
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      <div className="button-row">
        <Button className="button-outline" disabled={busy} onClick={dismiss}>
          Cancel
        </Button>
        <Button
          className="button-primary"
          disabled={busy}
          onClick={() => void confirm()}
        >
          {busy ? 'Please wait…' : confirmLabel}
        </Button>
      </div>
    </dialog>
  );
}
