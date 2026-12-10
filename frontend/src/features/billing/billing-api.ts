import { writeWithCsrf } from '@/features/auth/auth-api';
import {
  isCurrency,
  type BillingInterval,
  type Currency,
} from '@/features/membership/membership-api';
import { requestJson } from '@/shared/api/http-client';
import { isInstant, isRecord } from '@/shared/api/response-values';

const sessions = '/v1/billing/checkout/sessions';
const statuses = [
  'CREATING',
  'OPEN',
  'PROCESSING',
  'PAYMENT_CONFIRMED',
  'EXPIRED',
  'FAILED',
  'REQUIRES_RECONCILIATION',
] as const;

export type CheckoutStatus = (typeof statuses)[number];
export type Checkout = {
  id: string;
  tierPriceId: string;
  status: CheckoutStatus;
  creatorSlug: string;
  creatorName: string;
  tierName: string;
  amountMinor: number;
  currency: Currency;
  billingInterval: BillingInterval;
  createdAt: string;
  expiresAt: string | null;
  paidAt: string | null;
  subscriptionStatus: string | null;
};

export type History = {
  items: (Checkout & {
    checkoutId?: string;
    membershipId?: string;
    billingReason?: string;
  })[];
  total: number;
  page: number;
  size: number;
};

export function isCheckoutId(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(value)
  );
}

export function isCreatorSlug(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value.length <= 60 &&
    /^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(value)
  );
}

function checkoutStatus(value: unknown): value is CheckoutStatus {
  return statuses.some((status) => value === status);
}

export function billingCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

export function parseCheckout(value: unknown): Checkout {
  if (
    !isRecord(value) ||
    !isCheckoutId(value.id) ||
    !isCheckoutId(value.tierPriceId) ||
    !checkoutStatus(value.status) ||
    !isCreatorSlug(value.creatorSlug) ||
    typeof value.creatorName !== 'string' ||
    typeof value.tierName !== 'string' ||
    !billingCount(value.amountMinor) ||
    value.amountMinor === 0 ||
    !isCurrency(value.currency) ||
    (value.billingInterval !== 'MONTHLY' &&
      value.billingInterval !== 'YEARLY') ||
    !isInstant(value.createdAt) ||
    (value.paidAt != null && !isInstant(value.paidAt)) ||
    (value.expiresAt != null && !isInstant(value.expiresAt)) ||
    (value.subscriptionStatus != null &&
      typeof value.subscriptionStatus !== 'string')
  ) {
    throw new Error('Unexpected checkout response.');
  }
  return {
    id: value.id,
    tierPriceId: value.tierPriceId,
    status: value.status,
    creatorSlug: value.creatorSlug,
    creatorName: value.creatorName,
    tierName: value.tierName,
    amountMinor: value.amountMinor,
    currency: value.currency,
    billingInterval: value.billingInterval,
    createdAt: value.createdAt,
    expiresAt: value.expiresAt ?? null,
    paidAt: value.paidAt ?? null,
    subscriptionStatus: value.subscriptionStatus ?? null,
  };
}

export class UnsafeCheckoutLink extends Error {}

export function validateCheckoutLink(value: unknown): URL {
  const url =
    typeof value === 'string' && value === value.trim()
      ? URL.parse(value)
      : null;
  if (
    !url ||
    url.protocol !== 'https:' ||
    url.hostname !== 'checkout.stripe.com' ||
    url.port ||
    url.username ||
    url.password ||
    !/^\/[cg]\/pay\/cs_test_[A-Za-z0-9_]+$/.test(url.pathname)
  ) {
    throw new UnsafeCheckoutLink();
  }
  return url;
}

export function redirectToCheckout(url: URL) {
  window.location.assign(url.href);
}

function payable(data: unknown, status: Checkout) {
  const link = isRecord(data) ? data.url : undefined;
  if (link != null && status.status !== 'OPEN') throw new UnsafeCheckoutLink();
  return { status, url: link == null ? undefined : validateCheckoutLink(link) };
}

export async function beginCheckout(token: string, tierPriceId: string) {
  const data = await writeWithCsrf(sessions, {
    token,
    payload: { tierPriceId },
  });
  const status = parseCheckout(data);
  if (status.tierPriceId !== tierPriceId)
    throw new Error('Checkout price did not match the confirmed offer.');
  return payable(data, status);
}

export async function resumeCheckout(token: string, id: string) {
  const data = await writeWithCsrf(`${sessions}/${id}/resume`, { token });
  const status = parseCheckout(data);
  if (status.id !== id)
    throw new Error('Checkout response did not match the requested checkout.');
  return payable(data, status);
}

export async function readCheckout(
  token: string,
  id: string,
  signal?: AbortSignal,
) {
  const status = parseCheckout(
    await requestJson(`${sessions}/${id}`, {
      headers: { Authorization: `Bearer ${token}` },
      signal,
    }),
  );
  if (status.id !== id)
    throw new Error('Checkout response did not match the requested checkout.');
  return status;
}

export async function updateCheckout(
  token: string,
  id: string,
  action: 'refresh' | 'expire',
) {
  const status = parseCheckout(
    await writeWithCsrf(`${sessions}/${id}/${action}`, { token }),
  );
  if (status.id !== id)
    throw new Error('Checkout response did not match the requested checkout.');
  return status;
}

export function billingPage<T>(
  data: unknown,
  page: number,
  size: number,
  parse: (item: unknown) => T,
) {
  if (
    !isRecord(data) ||
    !Array.isArray(data.items) ||
    !billingCount(data.total) ||
    !billingCount(data.page) ||
    !billingCount(data.size) ||
    data.page !== page ||
    data.size < 1 ||
    data.size > size ||
    data.items.length > data.size
  ) {
    throw new Error('Unexpected billing page response.');
  }
  return {
    items: data.items.map(parse),
    total: data.total,
    page: data.page,
    size: data.size,
  };
}

export async function readPurchaseHistory(
  token: string,
  page: number,
  signal?: AbortSignal,
): Promise<History> {
  const data = await requestJson(`/v1/users/me/payments?page=${page}&size=20`, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
  return billingPage(data, page, 20, (item) => {
    const current = parseCheckout(item);
    if (!isRecord(item)) throw new Error('Unexpected payment reference.');
    const { checkoutId, membershipId, billingReason } = item;
    if (
      (checkoutId != null && !isCheckoutId(checkoutId)) ||
      (membershipId != null && !isCheckoutId(membershipId)) ||
      (billingReason != null && typeof billingReason !== 'string')
    ) {
      throw new Error('Unexpected payment reference.');
    }
    return {
      ...current,
      checkoutId: checkoutId ?? undefined,
      membershipId: membershipId ?? undefined,
      billingReason: billingReason ?? undefined,
    };
  });
}
