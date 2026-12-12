import { useQuery } from '@tanstack/react-query';
import { type FormEvent, useEffect, useRef, useState } from 'react';
import { useOutletContext } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { useAuth } from '@/features/auth/auth-context';
import type { OwnerCreator } from '@/features/creator/creator-api';
import { ProfileSkeleton } from '@/features/profile/profile-ui';
import { ApiError } from '@/shared/api/problem-details';
import {
  type AnalyticsFilter,
  type AnalyticsReport,
  type AnalyticsCurrency,
  type RangeChoice,
  exportAnalytics,
  loadAnalytics,
  isCalendarDate,
  isCurrency,
} from '@/features/analytics/analytics-api';
import { AnalyticsDashboard } from '@/features/analytics/analytics-dashboard';
import { formatInstant } from '@/features/analytics/analytics-format';
import '@/features/analytics/analytics.css';

const initialFilter: AnalyticsFilter = {
  choice: '30',
  start: '',
  end: '',
  timezone: 'UTC',
  currency: '',
};
const maxRangeDays = 366;
const oneDay = 86_400_000;
const maximumTimeout = 2_147_483_647;
const zones = [
  'UTC',
  ...Intl.supportedValuesOf('timeZone').filter((zone) => zone !== 'UTC'),
];

function calendarToday(zone: string) {
  const date = new Intl.DateTimeFormat('en', {
    timeZone: zone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  });
  const pieces = date.formatToParts(new Date());
  const part = (type: 'year' | 'month' | 'day') =>
    pieces.find((piece) => piece.type === type)?.value;
  return `${part('year')}-${part('month')}-${part('day')}`;
}

function validatedFilter(filter: AnalyticsFilter): AnalyticsFilter | string {
  const timezone = filter.timezone.trim();
  if (!/^[A-Za-z][A-Za-z0-9_+/-]{0,79}$/.test(timezone))
    return 'Enter a valid IANA timezone.';
  let today: string;
  try {
    today = calendarToday(timezone);
  } catch {
    return 'Enter a valid IANA timezone.';
  }
  if (filter.choice !== 'custom')
    return { ...filter, start: '', end: '', timezone };
  if (!isCalendarDate(filter.start) || !isCalendarDate(filter.end))
    return 'Enter a start date and an end date.';
  if (filter.start > filter.end)
    return 'The start date must be on or before the end date.';
  if (filter.end > today)
    return 'The end date must be today or earlier in the reporting timezone.';
  if (
    (Date.parse(filter.end) - Date.parse(filter.start)) / oneDay + 1 >
    maxRangeDays
  ) {
    return `Choose a range of ${maxRangeDays} days or fewer.`;
  }
  return { ...filter, timezone };
}

function retryAt(error: unknown, from: number) {
  if (!(error instanceof ApiError) || ![429, 503].includes(error.status))
    return 0;
  const header = error.retryAfter ?? '';
  if (/^\d+$/.test(header)) return from + Number(header) * 1000;
  const date = Date.parse(header);
  return Number.isFinite(date)
    ? date
    : error.status === 429
      ? from + 30_000
      : 0;
}

function useRetryWait(until: number) {
  const [unlockedAt, setUnlockedAt] = useState(0);
  useEffect(() => {
    if (!until) return;
    let timer: ReturnType<typeof setTimeout>;
    function schedule() {
      const remaining = until - Date.now();
      timer = setTimeout(
        remaining > maximumTimeout ? schedule : () => setUnlockedAt(until),
        Math.min(maximumTimeout, Math.max(0, remaining)),
      );
    }
    schedule();
    return () => clearTimeout(timer);
  }, [until]);
  return until > unlockedAt;
}

function failureMessage(error: unknown) {
  if (error instanceof ApiError) {
    if ([401, 403, 404].includes(error.status))
      return 'Analytics is available only in the owning creator’s Studio.';
    if (error.status === 429)
      return 'Analytics requests are temporarily limited. Try again after the cooldown.';
    if (error.status === 400)
      return 'Check the reporting dates and timezone, then apply the filters again.';
  }
  return 'Analytics could not be loaded. Try again shortly.';
}

function ExportControls({
  filter,
  viewerId,
}: {
  filter: AnalyticsFilter;
  viewerId: string;
}) {
  const { store } = useAuth();
  const [report, setReport] = useState<AnalyticsReport>('revenue');
  const [error, setError] = useState('');
  const [until, setUntil] = useState(0);
  const waiting = useRetryWait(until);
  const [pending, setPending] = useState(false);
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);

  async function download() {
    if (request.current || waiting) return;
    const active = new AbortController();
    request.current = active;
    setPending(true);
    setError('');
    try {
      const file = await store.authorized((token) =>
        exportAnalytics(filter, report, token, active.signal),
      );
      const viewer = store.snapshot();
      if (
        active.signal.aborted ||
        viewer.status !== 'authenticated' ||
        viewer.user.id !== viewerId
      )
        return;
      const url = URL.createObjectURL(file);
      try {
        const anchor = document.createElement('a');
        anchor.href = url;
        anchor.download = `creator-analytics-${report}.csv`;
        anchor.click();
      } finally {
        window.setTimeout(() => URL.revokeObjectURL(url), 1_000);
      }
    } catch (failure) {
      if (!active.signal.aborted) {
        setUntil(retryAt(failure, Date.now()));
        setError(
          failure instanceof ApiError && failure.status === 429
            ? 'Wait for the export cooldown before downloading again.'
            : 'The CSV could not be downloaded. Try again shortly.',
        );
      }
    } finally {
      if (!active.signal.aborted) setPending(false);
      request.current = null;
    }
  }

  return (
    <div className="analytics-export">
      <label className="analytics-field">
        Export report
        <select
          value={report}
          onChange={(event) => {
            const value = event.currentTarget.value;
            if (value === 'revenue' || value === 'tiers' || value === 'content')
              setReport(value);
          }}
        >
          <option value="revenue">Revenue</option>
          <option value="tiers">Membership tiers</option>
          <option value="content">Content engagement</option>
        </select>
      </label>
      <Button
        className="button-outline"
        onClick={() => void download()}
        disabled={pending || waiting}
      >
        {pending ? 'Preparing CSV…' : 'Download CSV'}
      </Button>
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
    </div>
  );
}

function AnalyticsWorkspace({
  viewerId,
  creatorId,
}: {
  viewerId: string;
  creatorId: string;
}) {
  const { store } = useAuth();
  const [draft, setDraft] = useState(initialFilter);
  const [filter, setFilter] = useState(initialFilter);
  const [currencies, setCurrencies] = useState<AnalyticsCurrency[]>([]);
  const [validation, setValidation] = useState('');
  const query = useQuery({
    queryKey: ['creator-analytics', viewerId, creatorId, filter],
    queryFn: async ({ signal }) => {
      const result = await store.authorized((token) =>
        loadAnalytics(filter, token, signal),
      );
      if (!signal.aborted) setCurrencies(result.currencies);
      return result;
    },
    staleTime: 60_000,
    gcTime: 0,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
    retryOnMount: false,
    retry: false,
  });
  const waiting = useRetryWait(retryAt(query.error, query.errorUpdatedAt));

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const verified = validatedFilter(draft);
    if (typeof verified === 'string') {
      setValidation(verified);
      return;
    }
    setValidation('');
    setFilter(verified);
  }

  return (
    <div className="analytics-workspace page-stack">
      <header className="page-heading">
        <h1>Creator analytics</h1>
        <p>
          Review collections, paid membership, audience and post engagement.
        </p>
      </header>
      <section
        className="surface analytics-section"
        aria-labelledby="analytics-filters"
      >
        <div className="analytics-report-heading">
          <h2 id="analytics-filters">Report controls</h2>
          {query.isSuccess && (
            <p className="muted analytics-period" role="status">
              Period {query.data.range.startDate} through{' '}
              {query.data.range.endDate} ({query.data.range.timezone}).{' '}
              Generated{' '}
              <time dateTime={query.data.generatedAt}>
                {formatInstant(
                  query.data.generatedAt,
                  query.data.range.timezone,
                )}
              </time>
              .
            </p>
          )}
        </div>
        <form className="analytics-filter-grid" onSubmit={apply}>
          <label className="analytics-field">
            Date range
            <select
              value={draft.choice}
              onChange={(event) =>
                setDraft({
                  ...draft,
                  choice: event.currentTarget.value as RangeChoice,
                })
              }
            >
              <option value="7">Last 7 days</option>
              <option value="30">Last 30 days</option>
              <option value="90">Last 90 days</option>
              <option value="custom">Custom range</option>
            </select>
          </label>
          {draft.choice === 'custom' && (
            <>
              <label className="analytics-field">
                Start date
                <input
                  type="date"
                  required
                  value={draft.start}
                  onChange={(event) =>
                    setDraft({ ...draft, start: event.currentTarget.value })
                  }
                />
              </label>
              <label className="analytics-field">
                End date
                <input
                  type="date"
                  required
                  value={draft.end}
                  onChange={(event) =>
                    setDraft({ ...draft, end: event.currentTarget.value })
                  }
                />
              </label>
            </>
          )}
          <label className="analytics-field">
            Reporting timezone
            <input
              list="analytics-timezones"
              required
              value={draft.timezone}
              onChange={(event) =>
                setDraft({ ...draft, timezone: event.currentTarget.value })
              }
            />
            <datalist id="analytics-timezones">
              {zones.map((zone) => (
                <option value={zone} key={zone} />
              ))}
            </datalist>
          </label>
          <label className="analytics-field">
            Currency
            <select
              value={draft.currency}
              onChange={(event) => {
                const value = event.currentTarget.value;
                setDraft({
                  ...draft,
                  currency: isCurrency(value) ? value : '',
                });
              }}
            >
              <option value="">All currencies</option>
              {currencies.map((currency) => (
                <option key={currency} value={currency}>
                  {currency}
                </option>
              ))}
            </select>
          </label>
          <div className="analytics-actions">
            <Button className="button-primary" type="submit" disabled={waiting}>
              Apply filters
            </Button>
            <Button
              className="button-outline"
              disabled={waiting || query.isFetching}
              onClick={() => void query.refetch()}
            >
              Refresh
            </Button>
          </div>
        </form>
        {validation && <FeedbackMessage error>{validation}</FeedbackMessage>}
        {query.isSuccess && (
          <ExportControls
            key={JSON.stringify(filter)}
            filter={filter}
            viewerId={viewerId}
          />
        )}
      </section>
      {query.isPending && <ProfileSkeleton label="Loading analytics…" />}
      {query.isError && (
        <FeedbackMessage error>{failureMessage(query.error)}</FeedbackMessage>
      )}
      {query.isSuccess && (
        <>
          <nav
            className="analytics-section-links"
            aria-label="Analytics sections"
          >
            <a href="#analytics-revenue">Revenue</a>
            <a href="#analytics-audience">Audience</a>
            <a href="#analytics-tiers">Membership tiers</a>
            <a href="#analytics-content">Content engagement</a>
            <a href="#analytics-activity">Recent activity</a>
          </nav>
          <AnalyticsDashboard data={query.data} />
        </>
      )}
    </div>
  );
}

export function CreatorAnalyticsPage() {
  const creator = useOutletContext<OwnerCreator>();
  const { state } = useAuth();
  if (state.status !== 'authenticated' || !creator) return null;
  return (
    <AnalyticsWorkspace
      key={`${state.user.id}:${creator.id}`}
      viewerId={state.user.id}
      creatorId={creator.id}
    />
  );
}
