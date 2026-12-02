import { useEffect, useRef } from 'react';
import { useBlocker, type Blocker } from 'react-router';

import { ConfirmationDialog } from './confirmation-dialog';

function UnsavedChangesDialog({
  blocker,
}: {
  blocker: Extract<Blocker, { state: 'blocked' }>;
}) {
  const leaving = useRef(false);
  return (
    <ConfirmationDialog
      title="Discard unsaved profile changes?"
      description="Your edits will be lost if you leave this page."
      confirmLabel="Discard changes"
      action={async () => {
        leaving.current = true;
        blocker.proceed();
      }}
      dismiss={() => {
        if (!leaving.current) blocker.reset();
      }}
    />
  );
}

export function UnsavedProfileWarning({ dirty }: { dirty: boolean }) {
  const blocker = useBlocker(dirty);
  useEffect(() => {
    if (!dirty) return;
    const warn = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty]);
  return blocker.state === 'blocked' ? (
    <UnsavedChangesDialog blocker={blocker} />
  ) : null;
}
