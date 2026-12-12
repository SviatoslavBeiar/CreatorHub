import { useState } from 'react';

import { Button } from '@/components/button';

import type { ConnectionStatus, Monetization } from './monetization-api';
import type { useMonetization } from './use-monetization';

const countries = new Intl.DisplayNames(undefined, { type: 'region' });
const syncTime = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});

const statusNames: Record<ConnectionStatus, string> = {
  NOT_CONNECTED: 'Not connected',
  CREATING: 'Setup in progress',
  ONBOARDING_REQUIRED: 'Onboarding required',
  VERIFICATION_PENDING: 'Verification pending',
  READY: 'Ready for future billing',
  RESTRICTED: 'Restricted',
  DISCONNECTED: 'Disconnected',
  SYNC_ERROR: 'Status unavailable',
};

const statusDescriptions: Record<ConnectionStatus, string> = {
  NOT_CONNECTED:
    'Connect a Stripe account to prepare for future memberships. Stripe handles business verification and banking details on its own site.',
  CREATING:
    'Stripe setup has started. Resume setup with the country you originally selected.',
  ONBOARDING_REQUIRED:
    'Stripe needs more information. Continue on Stripe to complete the remaining steps.',
  VERIFICATION_PENDING:
    'Stripe is reviewing the information you submitted. Refresh here after Stripe updates your account.',
  READY:
    'Stripe reports that both payment processing and payouts are ready in Sandbox.',
  RESTRICTED:
    'Stripe has limited some account capabilities. Review any remaining requirements or open the Stripe Dashboard.',
  DISCONNECTED:
    'This account is no longer available to CreatorHub. Contact the platform operator for help reconnecting it.',
  SYNC_ERROR:
    'CreatorHub could not confirm the latest Stripe status. Refresh the account to check again.',
};

function CountryForm({ summary, controls }: PanelProps) {
  const [selected, setSelected] = useState('');
  const country = summary.country ?? selected;

  return (
    <form
      className="profile-form w-full max-w-sm"
      onSubmit={(event) => {
        event.preventDefault();
        if (summary.supportedCountries.includes(country)) {
          void controls.run({ kind: 'connect', country });
        }
      }}
    >
      <label className="staff-field">
        Stripe account country
        <select
          value={country}
          disabled={Boolean(controls.pending) || Boolean(summary.country)}
          onChange={(event) => setSelected(event.target.value)}
          required
        >
          <option value="">Select a country</option>
          {summary.supportedCountries.map((code) => (
            <option key={code} value={code}>
              {countries.of(code)}
            </option>
          ))}
        </select>
      </label>
      <p className="muted text-sm">
        Use the country where you or your business is based. Your Stripe account
        country is fixed after setup starts.
      </p>
      <Button
        type="submit"
        className="button-primary justify-self-start"
        disabled={
          Boolean(controls.pending) ||
          !summary.supportedCountries.includes(country)
        }
      >
        {controls.pending === 'connect'
          ? 'Connecting…'
          : summary.country
            ? 'Resume Stripe connection'
            : 'Connect with Stripe'}
      </Button>
    </form>
  );
}

type PanelProps = {
  summary: Monetization;
  controls: ReturnType<typeof useMonetization>;
};

function ConnectionPanel({ summary, controls }: PanelProps) {
  const busy = Boolean(controls.pending);
  const [label, description] = connectionCopy(summary);
  return (
    <section className="surface" aria-label="Stripe connection status">
      <div className="staff-list-heading">
        <h2>Stripe connection</h2>
        <span className="badge badge-neutral">{label}</span>
      </div>
      <p className="muted">{description}</p>
      {summary.country && !summary.actions.connect && (
        <p>Stripe account country: {countries.of(summary.country)}</p>
      )}
      {summary.actions.connect && (
        <CountryForm summary={summary} controls={controls} />
      )}
      {(summary.actions.onboarding ||
        summary.actions.refresh ||
        summary.actions.dashboard) && (
        <div className="button-row">
          {summary.actions.onboarding && (
            <Button
              className="button-primary"
              disabled={busy}
              onClick={() => void controls.run({ kind: 'onboarding' })}
            >
              {controls.pending === 'onboarding'
                ? 'Opening Stripe…'
                : 'Continue onboarding'}
            </Button>
          )}
          {summary.actions.refresh && (
            <Button
              className="button-outline"
              disabled={busy || controls.refreshCoolingDown}
              onClick={() => void controls.run({ kind: 'refresh' })}
            >
              {controls.pending === 'refresh'
                ? 'Refreshing status…'
                : 'Refresh status'}
            </Button>
          )}
          {summary.actions.dashboard && (
            <Button
              className="button-outline"
              disabled={busy}
              onClick={() => void controls.run({ kind: 'dashboard' })}
            >
              {controls.pending === 'dashboard'
                ? 'Opening Dashboard…'
                : 'Open Stripe Dashboard'}
            </Button>
          )}
        </div>
      )}
    </section>
  );
}

function connectionCopy(
  summary: Monetization,
): [label: string, description: string] {
  if (!summary.enabled) {
    return [
      'Configuration unavailable',
      'Stripe Sandbox is unavailable in this environment. Contact the platform operator to configure it.',
    ];
  }
  if (summary.status === 'READY' && !summary.fresh) {
    return [
      'Status out of date',
      'Refresh the account to check Stripe’s current status.',
    ];
  }
  if (summary.status === 'CREATING' && !summary.actions.connect) {
    return [
      'Setup in progress',
      'CreatorHub could not confirm the existing connection. Contact the platform operator to resume setup.',
    ];
  }
  return [statusNames[summary.status], statusDescriptions[summary.status]];
}

function readiness(ready: boolean, current: boolean) {
  return current ? (ready ? 'Ready' : 'Restricted') : 'Unknown';
}

function ReadinessPanel({ summary }: { summary: Monetization }) {
  const { lastSyncedAt, fresh, requirements } = summary;
  const known = fresh && summary.enabled && summary.status !== 'DISCONNECTED';
  return (
    <section className="surface" aria-label="Stripe readiness">
      <h2>Stripe readiness</h2>
      <dl className="data-grid">
        <div className="studio-status-detail">
          <dt>Payment processing</dt>
          <dd>{readiness(summary.paymentReady, known)}</dd>
        </div>
        <div className="studio-status-detail">
          <dt>Payouts</dt>
          <dd>{readiness(summary.payoutReady, known)}</dd>
        </div>
        <div className="studio-status-detail">
          <dt>Onboarding details</dt>
          <dd>
            {known
              ? summary.detailsSubmitted
                ? 'Submitted'
                : 'Incomplete'
              : 'Unknown'}
          </dd>
        </div>
        <div className="studio-status-detail">
          <dt>Last synchronized</dt>
          <dd>
            {lastSyncedAt ? (
              <time dateTime={lastSyncedAt}>
                {syncTime.format(new Date(lastSyncedAt))}
              </time>
            ) : (
              'Awaiting first sync'
            )}
          </dd>
        </div>
      </dl>
      {lastSyncedAt && !known && (
        <p className="muted">
          The last Stripe result no longer reflects confirmed readiness.
        </p>
      )}
      {known && (
        <div>
          <h3 className="font-semibold">Stripe requirements</h3>
          <dl className="data-grid">
            <div>
              <dt>Due now</dt>
              <dd>{requirements.currentlyDue}</dd>
            </div>
            <div>
              <dt>Past due</dt>
              <dd>{requirements.pastDue}</dd>
            </div>
            <div>
              <dt>Under review</dt>
              <dd>{requirements.pendingVerification}</dd>
            </div>
          </dl>
        </div>
      )}
    </section>
  );
}

export function MonetizationPanel({ summary, controls }: PanelProps) {
  return (
    <>
      <ConnectionPanel summary={summary} controls={controls} />
      {summary.enabled && summary.country && (
        <ReadinessPanel summary={summary} />
      )}
    </>
  );
}
