import { isCurrency } from '@/features/membership/membership-api';
import { requestJson } from '@/shared/api/http-client';
import { isCount, isRecord } from '@/shared/api/response-values';

const dayMillis = 86_400_000;

export function isUtcDate(value: unknown): value is string {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value))
    return false;
  const date = new Date(`${value}T00:00:00Z`);
  return (
    Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value
  );
}

export type FinancialFilter = { from?: string; to?: string };

export function dateRangeError({ from, to }: FinancialFilter, today: string) {
  if (!from && !to) return '';
  if (!isUtcDate(from) || !isUtcDate(to)) return 'Enter both dates.';
  if (from > to) return 'Choose an end date on or after the start.';
  if (to > today) return 'The reporting period cannot extend into the future.';
  if ((Date.parse(to) - Date.parse(from)) / dayMillis >= 366) {
    return 'Choose a period of 366 days or fewer.';
  }
  return '';
}

function amount(value: unknown) {
  if (value == null) return null;
  if (typeof value !== 'string' || !/^-?\d+$/.test(value))
    throw new Error('Unexpected financial amount.');
  return value;
}

function count(value: unknown) {
  if (value == null) return null;
  if (!isCount(value)) throw new Error('Unexpected financial count.');
  return value;
}

function readCurrency(value: unknown) {
  if (!isRecord(value) || !isCurrency(value.currency))
    throw new Error('Unexpected financial currency.');
  return {
    currency: value.currency,
    grossMinor: amount(value.grossMinor),
    platformFeesMinor: amount(value.platformFeesMinor),
    afterPlatformFeesMinor: amount(value.afterPlatformFeesMinor),
    payments: count(value.payments),
    activePaidMemberships: count(value.activePaidMemberships),
  };
}

function readFinancialOverview(value: unknown) {
  if (
    !isRecord(value) ||
    !isUtcDate(value.from) ||
    !isUtcDate(value.to) ||
    (value.availability !== 'CURRENT' &&
      value.availability !== 'PARTIAL' &&
      value.availability !== 'UNAVAILABLE') ||
    (value.membershipAvailability !== 'CURRENT' &&
      value.membershipAvailability !== 'UNAVAILABLE') ||
    !Array.isArray(value.currencies)
  ) {
    throw new Error('Unexpected financial overview.');
  }
  return {
    from: value.from,
    to: value.to,
    availability: value.availability,
    membershipAvailability: value.membershipAvailability,
    currencies: value.currencies.map(readCurrency),
  };
}

export async function finance(
  token: string,
  filter: FinancialFilter,
  signal: AbortSignal,
) {
  const params = new URLSearchParams();
  if (filter.from && filter.to) {
    params.set('from', filter.from);
    params.set('to', filter.to);
  }
  const path = params.size
    ? (`/v1/admin/financial-overview?${params}` as const)
    : '/v1/admin/financial-overview';
  return readFinancialOverview(
    await requestJson(path, {
      headers: { Authorization: `Bearer ${token}` },
      signal,
    }),
  );
}
