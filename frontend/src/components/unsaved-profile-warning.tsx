import { useEffect, useRef } from 'react';
import { useBlocker, type Blocker } from 'react-router';

import { ConfirmationDialog } from './confirmation-dialog';

function UnsavedChangesDialog({
  blocker,
  context,
}: {
  blocker: Extract<Blocker, { state: 'blocked' }>;
  context: string;
}) {
  const leaving = useRef(false);
  return (
    <ConfirmationDialog
      title={`Discard unsaved ${context} changes?`}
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

export function UnsavedProfileWarning({
  dirty,
  context = 'profile',
}: {
  dirty: boolean;
  context?: string;
}) {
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
    <UnsavedChangesDialog blocker={blocker} context={context} />
  ) : null;
}
