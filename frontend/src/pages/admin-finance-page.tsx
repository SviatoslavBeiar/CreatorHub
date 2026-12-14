import { useState } from 'react';
import { useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { WorkspaceData } from '@/features/admin/admin-ui';
import { readFilterForm } from '@/features/admin/filter-params';
import {
  dateRangeError,
  finance,
  type FinancialFilter,
} from '@/features/admin/finance-api';
import { useWorkspaceQuery } from '@/features/admin/workspace-query';
import type { Currency } from '@/features/membership/membership-api';
import { formatMoney } from '@/features/membership/money';

const unavailable = 'Unavailable';

function displayAmount(amountMinor: string | null, currency: Currency) {
  return amountMinor === null
    ? unavailable
    : formatMoney({ amountMinor, currency });
}

export function AdminFinancePage() {
  const [params, setParams] = useSearchParams();
  const [error, setError] = useState('');
  const today = new Date().toISOString().slice(0, 10);
  const supplied = {
    from: params.get('from') ?? undefined,
    to: params.get('to') ?? undefined,
  };
  const invalid = dateRangeError(supplied, today);
  const filter: FinancialFilter = invalid ? {} : supplied;
  const query = useWorkspaceQuery(
    'admin',
    ['finance', filter],
    (token, signal) => finance(token, filter, signal),
  );

  return (
    <div className="page-stack staff-page">
      <header className="page-heading">
        <h1>Financial overview</h1>
        <p>
          Review recorded collections by currency and current paid membership
          counts.
        </p>
      </header>
      <section className="surface" aria-label="Reporting period">
        <form
          className="staff-filters audit-filters"
          key={`${supplied.from ?? ''}:${supplied.to ?? ''}`}
          onSubmit={(event) => {
            event.preventDefault();
            const next = readFilterForm(event.currentTarget, ['from', 'to']);
            const failure = dateRangeError(
              {
                from: next.get('from') ?? undefined,
                to: next.get('to') ?? undefined,
              },
              today,
            );
            setError(failure);
            if (!failure) setParams(next);
          }}
        >
          <label className="staff-field">
            Start date (UTC)
            <input
              type="date"
              name="from"
              max={today}
              defaultValue={supplied.from}
            />
          </label>
          <label className="staff-field">
            End date (UTC)
            <input
              type="date"
              name="to"
              max={today}
              defaultValue={supplied.to}
            />
          </label>
          <div className="button-row">
            <Button className="button-primary" type="submit">
              Apply dates
            </Button>
            <Button
              className="button-outline"
              onClick={() => {
                setError('');
                setParams({});
              }}
            >
              Use last 30 days
            </Button>
          </div>
        </form>
        {(error || invalid) && (
          <FeedbackMessage error>{error || invalid}</FeedbackMessage>
        )}
      </section>
      <WorkspaceData query={query} loading="Loading the financial overview…">
        {(data) => (
          <>
            <p className="muted" role="status">
              Collections from <time dateTime={data.from}>{data.from}</time>{' '}
              through <time dateTime={data.to}>{data.to}</time> UTC.
            </p>
            {data.availability === 'UNAVAILABLE' && (
              <FeedbackMessage>
                Collection history is unavailable.
              </FeedbackMessage>
            )}
            {data.availability === 'PARTIAL' && (
              <FeedbackMessage>
                Some collection or fee records are unavailable for this period.
              </FeedbackMessage>
            )}
            {data.membershipAvailability === 'UNAVAILABLE' && (
              <FeedbackMessage>
                Current paid membership counts are unavailable.
              </FeedbackMessage>
            )}
            {data.currencies.length === 0 &&
              data.availability === 'CURRENT' &&
              data.membershipAvailability === 'CURRENT' && (
                <section className="surface">
                  <p className="muted">
                    No recorded collections or active paid memberships.
                  </p>
                </section>
              )}
            {data.currencies.map((entry) => (
              <section
                key={entry.currency}
                className="surface"
                aria-label={`${entry.currency} financial overview`}
              >
                <h2>{entry.currency}</h2>
                <dl className="data-grid">
                  <div>
                    <dt>Gross collections</dt>
                    <dd>{displayAmount(entry.grossMinor, entry.currency)}</dd>
                  </div>
                  <div>
                    <dt>Recorded platform fees</dt>
                    <dd>
                      {displayAmount(entry.platformFeesMinor, entry.currency)}
                    </dd>
                  </div>
                  <div>
                    <dt>Collections after recorded platform fees</dt>
                    <dd>
                      {displayAmount(
                        entry.afterPlatformFeesMinor,
                        entry.currency,
                      )}
                    </dd>
                  </div>
                  <div>
                    <dt>Payments</dt>
                    <dd>{entry.payments ?? unavailable}</dd>
                  </div>
                  <div>
                    <dt>Current active paid memberships</dt>
                    <dd>{entry.activePaidMemberships ?? unavailable}</dd>
                  </div>
                </dl>
              </section>
            ))}
          </>
        )}
      </WorkspaceData>
    </div>
  );
}
