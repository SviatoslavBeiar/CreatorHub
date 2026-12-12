import { useEffect, useEffectEvent, useRef } from 'react';
import { Link, useLocation } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { MonetizationPanel } from '@/features/monetization/monetization-panel';
import {
  monetizationError,
  useMonetization,
} from '@/features/monetization/use-monetization';
import { ProfileQueryData } from '@/features/profile/profile-ui';

function MonetizationWorkspace({ returning = false }: { returning?: boolean }) {
  const controls = useMonetization();
  const { key } = useLocation();
  const started = useRef<string>(undefined);
  const summary = controls.query.data;
  const currentRead =
    controls.query.isFetchedAfterMount && controls.query.isSuccess;
  const alreadyReady =
    currentRead && summary?.fresh && summary.status === 'READY';
  const canRefresh = Boolean(
    currentRead && summary?.actions.refresh && !alreadyReady,
  );
  const synchronize = useEffectEvent(() => {
    void controls.run({ kind: 'refresh', returnVisit: key });
  });

  useEffect(() => {
    if (!returning || !canRefresh || started.current === key) return;
    started.current = key;
    synchronize();
  }, [returning, canRefresh, key]);

  return (
    <>
      <header className="page-heading page-actions">
        <div>
          <h1>Monetization</h1>
          <p>
            Manage your Stripe connection and check membership checkout
            readiness.
          </p>
        </div>
        {controls.query.data?.sandbox && (
          <span className="badge">Stripe Sandbox</span>
        )}
      </header>
      {returning && (
        <FeedbackMessage>
          {controls.refreshed || alreadyReady
            ? 'Stripe account status updated.'
            : 'Check your Stripe connection and any remaining steps below.'}
        </FeedbackMessage>
      )}
      {controls.error && (
        <FeedbackMessage error>{controls.error}</FeedbackMessage>
      )}
      {controls.notice && <FeedbackMessage>{controls.notice}</FeedbackMessage>}
      {!returning && controls.refreshed && (
        <FeedbackMessage>Stripe account status updated.</FeedbackMessage>
      )}
      <ProfileQueryData
        query={controls.query}
        loading="Loading monetization settings…"
        formatFailure={monetizationError}
      >
        {(summary) => (
          <MonetizationPanel summary={summary} controls={controls} />
        )}
      </ProfileQueryData>
      {summary && (
        <section className="surface" aria-label="Membership checkout">
          <div className="staff-list-heading">
            <h2>Membership checkout</h2>
            <span
              className={
                summary.checkoutAvailable ? 'badge' : 'badge badge-neutral'
              }
            >
              {summary.checkoutAvailable ? 'Available' : 'Unavailable'}
            </span>
          </div>
          {summary.checkoutAvailable ? (
            <p>Ready to accept Sandbox membership purchases.</p>
          ) : (
            <>
              <p>Membership checkout is unavailable.</p>
              <p className="muted">
                {!summary.checkoutEnabled
                  ? 'Sandbox checkout is disabled in this environment.'
                  : !summary.enabled
                    ? 'Stripe Connect is unavailable in this environment.'
                    : summary.status === 'NOT_CONNECTED' ||
                        summary.status === 'CREATING'
                      ? 'Connect a Stripe account to get started.'
                      : summary.status === 'ONBOARDING_REQUIRED'
                        ? 'Complete Stripe onboarding to accept purchases.'
                        : summary.status === 'VERIFICATION_PENDING'
                          ? 'Stripe is reviewing your onboarding details.'
                          : summary.status === 'RESTRICTED' ||
                              summary.status === 'DISCONNECTED'
                            ? 'Stripe currently restricts membership purchases.'
                            : !summary.fresh
                              ? 'Refresh the Stripe status to check payment readiness.'
                              : 'Stripe is still confirming checkout eligibility.'}
              </p>
            </>
          )}
          <p className="muted">
            Stripe Sandbox purchases use test payment data.
          </p>
        </section>
      )}
    </>
  );
}

export function MonetizationPage() {
  return <MonetizationWorkspace />;
}

export function MonetizationReturnPage() {
  return <MonetizationWorkspace returning />;
}

export function MonetizationRefreshPage() {
  const controls = useMonetization();
  return (
    <>
      <header className="page-heading">
        <h1>Renew Stripe onboarding link</h1>
        <p>
          Stripe links expire or can be used once. Create a fresh link to pick
          up where you left off.
        </p>
      </header>
      <ProfileQueryData
        query={controls.query}
        loading="Checking your Stripe connection…"
        formatFailure={monetizationError}
      >
        {(summary) => (
          <section className="surface" aria-label="Renew onboarding link">
            {summary.actions.onboarding ? (
              <Button
                className="button-primary justify-self-start"
                disabled={Boolean(controls.pending)}
                onClick={() => void controls.run({ kind: 'onboarding' })}
              >
                {controls.pending
                  ? 'Opening Stripe…'
                  : 'Create a new onboarding link'}
              </Button>
            ) : (
              <p>
                A new link is unavailable for this Stripe connection. Check your
                account status in Monetization.
              </p>
            )}
            {controls.error && (
              <FeedbackMessage error>{controls.error}</FeedbackMessage>
            )}
            <Link
              className="text-link justify-self-start"
              to="/studio/monetization"
            >
              Back to Monetization
            </Link>
          </section>
        )}
      </ProfileQueryData>
    </>
  );
}
