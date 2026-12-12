import { requestCsv, requestJson } from '@/shared/api/http-client';
import { isInstant, isRecord } from '@/shared/api/response-values';

export const currencies = ['PLN', 'USD', 'EUR', 'GBP'] as const;
export type AnalyticsCurrency = (typeof currencies)[number];
export type CurrencyFilter = AnalyticsCurrency | '';
export type RangeChoice = '7' | '30' | '90' | 'custom';
export type AnalyticsFilter = {
  choice: RangeChoice;
  start: string;
  end: string;
  timezone: string;
  currency: CurrencyFilter;
};
export type AnalyticsReport = 'revenue' | 'tiers' | 'content';
type Availability = 'CURRENT' | 'PARTIAL' | 'UNAVAILABLE';
export type RevenuePoint = {
  date: string;
  grossMinor: string;
  payments: number;
  newPaidMembers: number;
};
type Revenue = {
  currency: AnalyticsCurrency;
  grossMinor: string;
  platformFeesMinor: string | null;
  afterPlatformFeesMinor: string | null;
  payments: number;
  renewals: number;
  series: RevenuePoint[];
  recurring: {
    activeMembers: number;
    mrrMinor: string | null;
    arrMinor: string | null;
    arpuMinor: string | null;
  };
};
type Tier = {
  id: string;
  name: string;
  status: string;
  activeMembers: number;
  monthlyMembers: number;
  yearlyMembers: number;
  revenue: {
    currency: AnalyticsCurrency;
    grossMinor: string;
    payments: number;
    mrrMinor: string | null;
  }[];
};
type Engagement = {
  likes: number;
  undatedLikes: number;
  comments: number;
  replies: number;
};
type TopPost = Engagement & { id: string; title: string; status: string };
export type AnalyticsOverview = {
  generatedAt: string;
  financialHistoryStatus: Availability;
  range: {
    start: string;
    endExclusive: string;
    startDate: string;
    endDate: string;
    timezone: string;
    bucketDays: number;
  };
  currencies: AnalyticsCurrency[];
  revenue: Revenue[];
  members: {
    active: number;
    monthly: number;
    yearly: number;
    scheduledCancellations: number;
    expiredAccess: number;
    paymentProblems: number;
    newPaidMembers: number;
    endedMemberships: number;
    snapshotStatus: Availability;
    churnPercent: string | null;
    oldestLifecycleObservationAt: string | null;
  };
  audience: {
    followers: number;
    newSurvivingFollows: number;
    paidFollowers: number;
    uniqueCurrentAudience: number;
  };
  tiers: Tier[];
  tiersTruncated: boolean;
  content: Engagement & {
    publishedPosts: number;
    draftPosts: number;
    topPosts: TopPost[];
  };
  activity: { kind: string; occurredAt: string; label: string | null }[];
};

const endpoint = '/v1/creators/me/analytics';

export function isCurrency(value: unknown): value is AnalyticsCurrency {
  return currencies.some((currency) => currency === value);
}

function isAvailability(value: unknown): value is Availability {
  return value === 'CURRENT' || value === 'PARTIAL' || value === 'UNAVAILABLE';
}

export function isCalendarDate(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^\d{4}-\d{2}-\d{2}$/.test(value) &&
    isInstant(value) &&
    new Date(value).toISOString().slice(0, 10) === value
  );
}

function validMoney(value: unknown): value is string {
  return typeof value === 'string' && /^-?(?:0|[1-9]\d{0,99})$/.test(value);
}

function nullableMoney(value: unknown): value is string | null {
  return value === null || validMoney(value);
}

function validCounts(item: Record<string, unknown>, keys: string[]) {
  return keys.every((key) => {
    const value = item[key];
    return (
      typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
    );
  });
}

function isRevenuePoint(value: unknown): value is RevenuePoint {
  return (
    isRecord(value) &&
    isCalendarDate(value.date) &&
    validMoney(value.grossMinor) &&
    validCounts(value, ['payments', 'newPaidMembers'])
  );
}

function isRevenue(value: unknown): value is Revenue {
  if (!isRecord(value) || !isRecord(value.recurring)) return false;
  const { recurring } = value;
  return (
    isCurrency(value.currency) &&
    validMoney(value.grossMinor) &&
    nullableMoney(value.platformFeesMinor) &&
    nullableMoney(value.afterPlatformFeesMinor) &&
    validCounts(value, ['payments', 'renewals']) &&
    Array.isArray(value.series) &&
    value.series.every(isRevenuePoint) &&
    validCounts(recurring, ['activeMembers']) &&
    nullableMoney(recurring.mrrMinor) &&
    nullableMoney(recurring.arrMinor) &&
    nullableMoney(recurring.arpuMinor)
  );
}

function isTier(value: unknown): value is Tier {
  return (
    isRecord(value) &&
    typeof value.id === 'string' &&
    typeof value.name === 'string' &&
    typeof value.status === 'string' &&
    validCounts(value, ['activeMembers', 'monthlyMembers', 'yearlyMembers']) &&
    Array.isArray(value.revenue) &&
    value.revenue.every(
      (row: unknown) =>
        isRecord(row) &&
        isCurrency(row.currency) &&
        validMoney(row.grossMinor) &&
        nullableMoney(row.mrrMinor) &&
        validCounts(row, ['payments']),
    )
  );
}

function validEngagement(item: Record<string, unknown>) {
  return validCounts(item, ['likes', 'undatedLikes', 'comments', 'replies']);
}

function isOverview(value: unknown): value is AnalyticsOverview {
  if (!isRecord(value)) return false;
  const { range, members, audience, content } = value;
  return (
    isInstant(value.generatedAt) &&
    isAvailability(value.financialHistoryStatus) &&
    isRecord(range) &&
    isInstant(range.start) &&
    isInstant(range.endExclusive) &&
    isCalendarDate(range.startDate) &&
    isCalendarDate(range.endDate) &&
    typeof range.timezone === 'string' &&
    [1, 7, 30].some((days) => days === range.bucketDays) &&
    Array.isArray(value.currencies) &&
    value.currencies.every(isCurrency) &&
    Array.isArray(value.revenue) &&
    value.revenue.every(isRevenue) &&
    isRecord(members) &&
    validCounts(members, [
      'active',
      'monthly',
      'yearly',
      'scheduledCancellations',
      'expiredAccess',
      'paymentProblems',
      'newPaidMembers',
      'endedMemberships',
    ]) &&
    isAvailability(members.snapshotStatus) &&
    (members.churnPercent === null ||
      (typeof members.churnPercent === 'string' &&
        /^\d+(?:\.\d+)?$/.test(members.churnPercent))) &&
    (members.oldestLifecycleObservationAt === null ||
      isInstant(members.oldestLifecycleObservationAt)) &&
    isRecord(audience) &&
    validCounts(audience, [
      'followers',
      'newSurvivingFollows',
      'paidFollowers',
      'uniqueCurrentAudience',
    ]) &&
    Array.isArray(value.tiers) &&
    value.tiers.every(isTier) &&
    typeof value.tiersTruncated === 'boolean' &&
    isRecord(content) &&
    validCounts(content, ['publishedPosts', 'draftPosts']) &&
    validEngagement(content) &&
    Array.isArray(content.topPosts) &&
    content.topPosts.every(
      (post: unknown) =>
        isRecord(post) &&
        typeof post.id === 'string' &&
        typeof post.title === 'string' &&
        typeof post.status === 'string' &&
        validEngagement(post),
    ) &&
    Array.isArray(value.activity) &&
    value.activity.every(
      (event: unknown) =>
        isRecord(event) &&
        typeof event.kind === 'string' &&
        isInstant(event.occurredAt) &&
        (event.label === null || typeof event.label === 'string'),
    )
  );
}

function search(filter: AnalyticsFilter) {
  const params = new URLSearchParams({ timezone: filter.timezone });
  if (filter.choice === 'custom') {
    params.set('start', filter.start);
    params.set('end', filter.end);
  } else {
    params.set('days', filter.choice);
  }
  if (filter.currency) params.set('currency', filter.currency);
  return params;
}

export async function loadAnalytics(
  filter: AnalyticsFilter,
  token: string,
  signal: AbortSignal,
) {
  const value = await requestJson(`${endpoint}/overview?${search(filter)}`, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
  if (!isOverview(value)) throw new Error('Unexpected analytics response.');
  return value;
}

export function exportAnalytics(
  filter: AnalyticsFilter,
  report: AnalyticsReport,
  token: string,
  signal: AbortSignal,
) {
  const params = search(filter);
  params.set('report', report);
  return requestCsv(`${endpoint}/export?${params}`, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
}
