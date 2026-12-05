import { writeWithCsrf } from '@/features/auth/auth-api';
import { requestJson } from '@/shared/api/http-client';
import { isInstant, isRecord } from '@/shared/api/response-values';

const root = '/v1/creators/me/monetization';

const statuses = [
  'NOT_CONNECTED',
  'CREATING',
  'ONBOARDING_REQUIRED',
  'VERIFICATION_PENDING',
  'READY',
  'RESTRICTED',
  'DISCONNECTED',
  'SYNC_ERROR',
] as const;

export type ConnectionStatus = (typeof statuses)[number];
export type LinkAction = 'onboarding' | 'dashboard';

export type Monetization = {
  enabled: boolean;
  sandbox: boolean;
  status: ConnectionStatus;
  country: string | null;
  supportedCountries: string[];
  detailsSubmitted: boolean;
  paymentReady: boolean;
  payoutReady: boolean;
  requirements: {
    currentlyDue: number;
    pastDue: number;
    pendingVerification: number;
  };
  lastSyncedAt: string | null;
  fresh: boolean;
  actions: Record<'connect' | 'onboarding' | 'refresh' | 'dashboard', boolean>;
  checkoutAvailable: boolean;
  checkoutEnabled?: boolean;
};

function connectionStatus(value: unknown): value is ConnectionStatus {
  return statuses.some((status) => status === value);
}

function countryCode(value: unknown): value is string {
  return typeof value === 'string' && /^[A-Z]{2}$/.test(value);
}

function count(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function summary(value: unknown): Monetization {
  if (
    !isRecord(value) ||
    typeof value.enabled !== 'boolean' ||
    typeof value.sandbox !== 'boolean' ||
    !connectionStatus(value.status) ||
    (value.country != null && !countryCode(value.country)) ||
    !Array.isArray(value.supportedCountries) ||
    !value.supportedCountries.every(countryCode) ||
    typeof value.detailsSubmitted !== 'boolean' ||
    typeof value.paymentReady !== 'boolean' ||
    typeof value.payoutReady !== 'boolean' ||
    (value.lastSyncedAt != null && !isInstant(value.lastSyncedAt)) ||
    typeof value.fresh !== 'boolean' ||
    typeof value.checkoutAvailable !== 'boolean' ||
    (value.checkoutEnabled !== undefined &&
      typeof value.checkoutEnabled !== 'boolean')
  ) {
    throw new Error('Unexpected monetization response.');
  }
  const { requirements, actions } = value;
  if (
    !isRecord(requirements) ||
    !count(requirements.currentlyDue) ||
    !count(requirements.pastDue) ||
    !count(requirements.pendingVerification) ||
    !isRecord(actions) ||
    typeof actions.connect !== 'boolean' ||
    typeof actions.onboarding !== 'boolean' ||
    typeof actions.refresh !== 'boolean' ||
    typeof actions.dashboard !== 'boolean'
  ) {
    throw new Error('Unexpected monetization actions or requirements.');
  }
  return {
    enabled: value.enabled,
    sandbox: value.sandbox,
    status: value.status,
    country: value.country ?? null,
    supportedCountries: value.supportedCountries,
    detailsSubmitted: value.detailsSubmitted,
    paymentReady: value.paymentReady,
    payoutReady: value.payoutReady,
    requirements: {
      currentlyDue: requirements.currentlyDue,
      pastDue: requirements.pastDue,
      pendingVerification: requirements.pendingVerification,
    },
    lastSyncedAt: value.lastSyncedAt ?? null,
    fresh: value.fresh,
    actions: {
      connect: actions.connect,
      onboarding: actions.onboarding,
      refresh: actions.refresh,
      dashboard: actions.dashboard,
    },
    checkoutAvailable: value.checkoutAvailable,
    checkoutEnabled: value.checkoutEnabled === true,
  };
}

export async function readMonetization(token: string, signal?: AbortSignal) {
  return summary(
    await requestJson(root, {
      headers: { Authorization: `Bearer ${token}` },
      signal,
    }),
  );
}

export async function connect(token: string, country: string) {
  return summary(
    await writeWithCsrf(`${root}/connect`, { token, payload: { country } }),
  );
}

export async function refresh(token: string) {
  return summary(await writeWithCsrf(`${root}/refresh`, { token }));
}

export class UnsafeStripeLink extends Error {}

export function validateStripeLink(value: unknown): URL {
  const url =
    typeof value === 'string' && value === value.trim()
      ? URL.parse(value)
      : null;
  if (
    !url ||
    url.protocol !== 'https:' ||
    url.username ||
    url.password ||
    url.port ||
    url.hostname !== 'connect.stripe.com'
  ) {
    throw new UnsafeStripeLink();
  }
  return url;
}

export async function stripeLink(token: string, action: LinkAction) {
  const value = await writeWithCsrf(`${root}/${action}-link`, { token });
  return validateStripeLink(isRecord(value) ? value.url : undefined);
}

export function visitStripe(url: URL) {
  window.location.assign(url.href);
}
