import { writeWithCsrf } from '@/features/auth/auth-api';
import {
  isCurrency,
  type Currency,
} from '@/features/membership/membership-api';
import { requestJson } from '@/shared/api/http-client';
import { readImageUrl } from '@/shared/api/profile-media';
import { isInstant, isRecord } from '@/shared/api/response-values';
import {
  billingCount,
  billingPage,
  isCheckoutId,
  parseCheckout,
  type Checkout,
} from './billing-api';

const memberships = '/v1/users/me/memberships';

export type Membership = Checkout & {
  checkoutId: string | null;
  creatorAvatarUrl?: string;
  initialPaymentStatus: string | null;
  subscriptionStartedAt: string | null;
  billingPeriodStart: string | null;
  billingPeriodEnd: string | null;
  cancelAtPeriodEnd: boolean;
  cancelAt: string | null;
  endedAt: string | null;
  latestInvoiceStatus: string | null;
  latestInvoicePaymentState: string | null;
  lastSyncedAt: string | null;
  syncStatus: string | null;
  nextBillingAt: string | null;
  verifiedPaidThrough: string | null;
  canCancel: boolean;
  canResume: boolean;
};

export type Invoice = {
  id: string;
  status: string;
  paymentState: string | null;
  billingReason: string | null;
  currency: Currency;
  amountDueMinor: number;
  amountPaidMinor: number;
  amountRemainingMinor: number;
  periodStart: string | null;
  periodEnd: string | null;
  createdAt: string | null;
  paidAt: string | null;
  nextPaymentAttempt: string | null;
};

export type SubscriptionAction = 'cancel' | 'resume' | 'refresh';

function instant(value: unknown): string | null {
  if (value == null) return null;
  if (isInstant(value)) return value;
  throw new Error('Unexpected billing timestamp.');
}

function optionalStatus(value: unknown): string | null {
  if (value == null) return null;
  if (typeof value === 'string' && /^[A-Za-z_]{1,48}$/.test(value))
    return value;
  throw new Error('Unexpected billing state.');
}

function membership(value: unknown): Membership {
  const checkout = parseCheckout(value);
  if (
    !isRecord(value) ||
    (value.checkoutId != null && !isCheckoutId(value.checkoutId))
  ) {
    throw new Error('Unexpected membership response.');
  }
  return {
    ...checkout,
    checkoutId: value.checkoutId ?? null,
    creatorAvatarUrl: readImageUrl(value.creatorAvatarUrl, 'creators'),
    initialPaymentStatus: optionalStatus(value.initialPaymentStatus),
    subscriptionStartedAt: instant(value.subscriptionStartedAt),
    billingPeriodStart: instant(value.billingPeriodStart),
    billingPeriodEnd: instant(value.billingPeriodEnd),
    cancelAtPeriodEnd: value.cancelAtPeriodEnd === true,
    cancelAt: instant(value.cancelAt),
    endedAt: instant(value.endedAt),
    latestInvoiceStatus: optionalStatus(value.latestInvoiceStatus),
    latestInvoicePaymentState: optionalStatus(value.latestInvoicePaymentState),
    lastSyncedAt: instant(value.lastSyncedAt),
    syncStatus: optionalStatus(value.syncStatus),
    nextBillingAt: instant(value.nextBillingAt),
    verifiedPaidThrough: instant(value.verifiedPaidThrough),
    canCancel: value.canCancel === true,
    canResume: value.canResume === true,
  };
}

function invoice(value: unknown): Invoice {
  if (
    !isRecord(value) ||
    !isCheckoutId(value.id) ||
    !isCurrency(value.currency) ||
    !billingCount(value.amountDueMinor) ||
    !billingCount(value.amountPaidMinor) ||
    !billingCount(value.amountRemainingMinor)
  ) {
    throw new Error('Unexpected invoice response.');
  }
  return {
    id: value.id,
    status: optionalStatus(value.status) ?? 'unknown',
    paymentState: optionalStatus(value.paymentState),
    billingReason: optionalStatus(value.billingReason),
    currency: value.currency,
    amountDueMinor: value.amountDueMinor,
    amountPaidMinor: value.amountPaidMinor,
    amountRemainingMinor: value.amountRemainingMinor,
    periodStart: instant(value.periodStart),
    periodEnd: instant(value.periodEnd),
    createdAt: instant(value.createdAt),
    paidAt: instant(value.paidAt),
    nextPaymentAttempt: instant(value.nextPaymentAttempt),
  };
}

function read(path: `/${string}`, token: string, signal?: AbortSignal) {
  return requestJson(path, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
}

export async function readMemberships(
  token: string,
  page: number,
  signal?: AbortSignal,
  creatorSlug?: string,
) {
  const size = creatorSlug ? 1 : 20;
  const params = new URLSearchParams({
    page: String(page),
    size: String(size),
  });
  if (creatorSlug) {
    params.set('creatorSlug', creatorSlug);
    params.set('blockingOnly', 'true');
  }
  const data = await read(`${memberships}?${params}`, token, signal);
  const result = billingPage(data, page, size, membership);
  if (
    creatorSlug &&
    result.items.some((item) => item.creatorSlug !== creatorSlug)
  ) {
    throw new Error('Unexpected creator membership response.');
  }
  return result;
}

export async function readMembership(
  token: string,
  id: string,
  signal?: AbortSignal,
) {
  const result = membership(await read(`${memberships}/${id}`, token, signal));
  if (result.id !== id) throw new Error('Unexpected membership response.');
  return result;
}

export async function readInvoices(
  token: string,
  id: string,
  page: number,
  signal?: AbortSignal,
) {
  const data = await read(
    `${memberships}/${id}/invoices?page=${page}&size=20`,
    token,
    signal,
  );
  return billingPage(data, page, 20, invoice);
}

export async function updateMembership(
  token: string,
  id: string,
  action: SubscriptionAction,
) {
  const result = membership(
    await writeWithCsrf(`${memberships}/${id}/${action}`, { token }),
  );
  if (result.id !== id) throw new Error('Unexpected membership response.');
  return result;
}

export class UnsafePortalLink extends Error {}

export function validatePortalLink(value: unknown) {
  const url =
    typeof value === 'string' && value === value.trim()
      ? URL.parse(value)
      : null;
  if (
    !url ||
    url.protocol !== 'https:' ||
    url.hostname !== 'billing.stripe.com' ||
    url.port ||
    url.username ||
    url.password ||
    url.pathname !== '/p/session' ||
    url.hash ||
    !/^\?secret=test_[A-Za-z0-9_-]+$/.test(url.search)
  ) {
    throw new UnsafePortalLink();
  }
  return url;
}

export async function createPortalSession(token: string) {
  const result = await writeWithCsrf('/v1/users/me/billing/portal-session', {
    token,
    payload: {},
  });
  return validatePortalLink(isRecord(result) ? result.url : undefined);
}

export function redirectToPortal(url: URL) {
  window.location.assign(url.href);
}
