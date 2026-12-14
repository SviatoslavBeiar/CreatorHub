import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { useAuth } from '@/features/auth/auth-context';
import { isUuid } from '@/shared/api/response-values';

import { reportTargets, type ReportResource } from './report-model';

const ReportDialog = lazy(async () => ({
  default: (await import('./report-dialog')).ReportDialog,
}));

function SignedInReportControl({
  target,
  userId,
}: {
  target: ReportResource;
  userId: string;
}) {
  const [open, setOpen] = useState(false);
  const [submitted, setSubmitted] = useState(false);
  const history = useRef<HTMLAnchorElement>(null);

  useEffect(() => {
    if (submitted) history.current?.focus();
  }, [submitted]);

  if (submitted) {
    return (
      <FeedbackMessage>
        Report submitted.{' '}
        <Link ref={history} className="text-link" to="/reports">
          View my reports
        </Link>
      </FeedbackMessage>
    );
  }
  return (
    <>
      <Button
        className="button-outline"
        aria-haspopup="dialog"
        onClick={() => setOpen(true)}
      >
        Report {reportTargets[target.targetType].toLowerCase()}
      </Button>
      {open && (
        <Suspense
          fallback={<FeedbackMessage>Opening report form…</FeedbackMessage>}
        >
          <ReportDialog
            target={target}
            userId={userId}
            dismiss={() => setOpen(false)}
            onSubmitted={() => setSubmitted(true)}
          />
        </Suspense>
      )}
    </>
  );
}

export function ReportControl(target: ReportResource) {
  const { state } = useAuth();
  if (
    state.status !== 'authenticated' ||
    (target.targetType === 'USER'
      ? !target.targetUsername
      : !isUuid(target.targetId))
  )
    return null;
  const identifier =
    target.targetType === 'USER' ? target.targetUsername : target.targetId;
  return (
    <SignedInReportControl
      key={`${state.user.id}:${target.targetType}:${identifier}`}
      target={target}
      userId={state.user.id}
    />
  );
}
