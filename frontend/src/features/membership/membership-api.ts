import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestJson } from '@/shared/api/http-client';
import { isInstant, isRecord } from '@/shared/api/response-values';

const creatorRoot = '/v1/creators';
const workspace = '/v1/creators/me/tiers';
export const currencies = ['USD', 'EUR', 'PLN', 'GBP'] as const;
export type Currency = (typeof currencies)[number];
export type BillingInterval = 'MONTHLY' | 'YEARLY';
export type TierStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';
export type LifecycleAction = 'publish' | 'unpublish' | 'archive';

export type PublicPrice = {
  amountMinor: number;
  currency: Currency;
  billingInterval: BillingInterval;
  tierPriceId?: string;
  checkoutAvailable?: boolean;
};
export type Price = PublicPrice & {
  id: string;
  versionNumber: number;
  createdAt: string;
  retiredAt: string | null;
};
export type PublicTier = {
  id: string;
  name: string;
  description: string;
  sortOrder: number;
  benefits: string[];
  monthlyPrice: PublicPrice | null;
  yearlyPrice: PublicPrice | null;
  annualSavingsPercent: number | null;
};
export type Tier = Omit<PublicTier, 'monthlyPrice' | 'yearlyPrice'> & {
  status: TierStatus;
  monthlyPrice: Price | null;
  yearlyPrice: Price | null;
  firstPublishedAt: string | null;
  archivedAt: string | null;
  readiness: string[];
};
type PricingRules = {
  currency: Currency | null;
  maxAmountMinor: number;
};
export type Workspace = PricingRules & { tiers: Tier[] };
export type PriceHistory = PricingRules & { prices: Price[] };
export type TierInput = {
  name: string;
  description: string;
  benefits: string[];
};
export type OfferInput = {
  amountMinor: number;
  currency: Currency;
  expectedCurrentPriceId: string | null;
};

function unexpected(): never {
  throw new Error('Unexpected membership response.');
}

export function isCurrency(value: unknown): value is Currency {
  return currencies.some((currency) => currency === value);
}

function integer(
  value: unknown,
  min: number,
  max = Number.MAX_SAFE_INTEGER,
): value is number {
  return (
    typeof value === 'number' &&
    Number.isSafeInteger(value) &&
    value >= min &&
    value <= max
  );
}

function strings(value: unknown): value is string[] {
  return (
    Array.isArray(value) && value.every((item) => typeof item === 'string')
  );
}

function readPriceTerms(value: unknown): PublicPrice {
  if (
    !isRecord(value) ||
    !integer(value.amountMinor, 1, 1_000_000_000) ||
    !isCurrency(value.currency) ||
    (value.billingInterval !== 'MONTHLY' && value.billingInterval !== 'YEARLY')
  )
    return unexpected();
  return {
    amountMinor: value.amountMinor,
    currency: value.currency,
    billingInterval: value.billingInterval,
    ...(typeof value.tierPriceId === 'string' &&
    typeof value.checkoutAvailable === 'boolean'
      ? {
          tierPriceId: value.tierPriceId,
          checkoutAvailable: value.checkoutAvailable,
        }
      : {}),
  };
}

function readPrice(value: unknown): Price {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    !integer(value.versionNumber, 1) ||
    !isInstant(value.createdAt) ||
    !(value.retiredAt === null || isInstant(value.retiredAt))
  )
    return unexpected();
  return {
    ...readPriceTerms(value),
    id: value.id,
    versionNumber: value.versionNumber,
    createdAt: value.createdAt,
    retiredAt: value.retiredAt,
  };
}

function readPublicTier(value: unknown): PublicTier {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.name !== 'string' ||
    typeof value.description !== 'string' ||
    !integer(value.sortOrder, 0) ||
    !strings(value.benefits) ||
    !(
      value.annualSavingsPercent === null ||
      integer(value.annualSavingsPercent, 1, 99)
    )
  )
    return unexpected();
  return {
    id: value.id,
    name: value.name,
    description: value.description,
    sortOrder: value.sortOrder,
    benefits: value.benefits,
    monthlyPrice:
      value.monthlyPrice === null ? null : readPriceTerms(value.monthlyPrice),
    yearlyPrice:
      value.yearlyPrice === null ? null : readPriceTerms(value.yearlyPrice),
    annualSavingsPercent: value.annualSavingsPercent,
  };
}

function readTier(value: unknown): Tier {
  if (
    !isRecord(value) ||
    (value.status !== 'DRAFT' &&
      value.status !== 'PUBLISHED' &&
      value.status !== 'ARCHIVED') ||
    !(value.firstPublishedAt === null || isInstant(value.firstPublishedAt)) ||
    !(value.archivedAt === null || isInstant(value.archivedAt)) ||
    !strings(value.readiness)
  )
    return unexpected();
  return {
    ...readPublicTier(value),
    status: value.status,
    monthlyPrice:
      value.monthlyPrice === null ? null : readPrice(value.monthlyPrice),
    yearlyPrice:
      value.yearlyPrice === null ? null : readPrice(value.yearlyPrice),
    firstPublishedAt: value.firstPublishedAt,
    archivedAt: value.archivedAt,
    readiness: value.readiness,
  };
}

function readPricingRules(value: Record<string, unknown>): PricingRules {
  if (
    !(value.currency === null || isCurrency(value.currency)) ||
    !integer(value.maxAmountMinor, 1, 1_000_000_000)
  )
    return unexpected();
  return { currency: value.currency, maxAmountMinor: value.maxAmountMinor };
}

function readHistory(value: unknown): PriceHistory {
  if (!isRecord(value) || !Array.isArray(value.prices)) return unexpected();
  return { ...readPricingRules(value), prices: value.prices.map(readPrice) };
}

function authorizedRead(
  path: `/${string}`,
  token: string,
  signal?: AbortSignal,
) {
  return requestJson(path, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
}

function tierPath(tierId: string): `/${string}` {
  return `${workspace}/${encodeURIComponent(tierId)}`;
}

function offerPath(tierId: string, interval: BillingInterval): `/${string}` {
  return `${tierPath(tierId)}/prices/${interval.toLowerCase()}`;
}

export async function list(
  token: string,
  signal?: AbortSignal,
): Promise<Workspace> {
  const value = await authorizedRead(workspace, token, signal);
  if (!isRecord(value) || !Array.isArray(value.tiers)) return unexpected();
  return { ...readPricingRules(value), tiers: value.tiers.map(readTier) };
}

export async function tier(
  token: string,
  tierId: string,
  signal?: AbortSignal,
) {
  return readTier(await authorizedRead(tierPath(tierId), token, signal));
}

export async function prices(
  token: string,
  tierId: string,
  signal?: AbortSignal,
) {
  return readHistory(
    await authorizedRead(`${tierPath(tierId)}/prices`, token, signal),
  );
}

export async function publicTiers(
  slug: string,
  signal?: AbortSignal,
): Promise<PublicTier[]> {
  const value = await requestJson(
    `${creatorRoot}/${encodeURIComponent(slug)}/tiers`,
    { signal },
  );
  if (!isRecord(value) || !Array.isArray(value.tiers)) return unexpected();
  return value.tiers.map(readPublicTier);
}

export async function save(
  token: string,
  tierId: string | undefined,
  payload: TierInput,
) {
  return readTier(
    await writeWithCsrf(tierId ? tierPath(tierId) : workspace, {
      token,
      method: tierId ? 'PATCH' : 'POST',
      payload,
    }),
  );
}

export async function lifecycle(
  token: string,
  tierId: string,
  action: LifecycleAction,
) {
  return readTier(
    await writeWithCsrf(`${tierPath(tierId)}/${action}`, { token }),
  );
}

export function remove(token: string, tierId: string) {
  return writeWithCsrf(tierPath(tierId), { token, method: 'DELETE' });
}

export function reorder(token: string, tierIds: string[]) {
  return writeWithCsrf(`${workspace}/order`, {
    token,
    method: 'PUT',
    payload: { tierIds },
  });
}

export async function offer(
  token: string,
  tierId: string,
  interval: BillingInterval,
  payload: OfferInput,
) {
  return readHistory(
    await writeWithCsrf(offerPath(tierId, interval), {
      token,
      method: 'PUT',
      payload,
    }),
  );
}

export async function retire(token: string, tierId: string, price: Price) {
  const query = new URLSearchParams({ priceId: price.id });
  return readHistory(
    await writeWithCsrf(
      `${offerPath(tierId, price.billingInterval)}?${query}`,
      { token, method: 'DELETE' },
    ),
  );
}
