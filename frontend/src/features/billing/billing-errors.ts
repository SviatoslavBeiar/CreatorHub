import { messageFor } from '@/features/auth/auth-fields';
import { ApiError } from '@/shared/api/problem-details';
import { UnsafeCheckoutLink } from './billing-api';
import { UnsafePortalLink } from './subscription-api';

export function checkoutError(error: unknown): string {
  if (error instanceof UnsafeCheckoutLink) {
    return 'Stripe returned an unexpected Checkout link.';
  }
  if (error instanceof ApiError) {
    switch (error.problem?.code) {
      case 'billing_price_unavailable':
        return 'This offer has changed. Close this dialog and review the current price before continuing.';
      case 'billing_purchase_conflict':
        return 'You already have a pending purchase or membership with this creator. Return to your existing checkout or view your memberships.';
      case 'billing_checkout_currency_conflict':
        return 'You have an active membership or pending checkout in another currency. Review My memberships before switching currencies.';
      case 'billing_checkout_disabled':
        return 'Sandbox checkout is currently unavailable.';
      case 'billing_self_purchase':
        return 'You cannot purchase your own membership.';
      case 'billing_checkout_busy':
      case 'billing_reconciliation_required':
        return 'This checkout needs more time. Check its current status before trying again.';
      case 'billing_checkout_not_found':
        return 'This checkout is unavailable.';
      case 'billing_provider_unavailable':
        return 'Stripe could not complete this request. Check the checkout status before trying again.';
    }
  }
  return messageFor(error);
}

export function subscriptionError(error: unknown): string {
  if (error instanceof UnsafePortalLink)
    return 'Stripe returned an unexpected Billing Portal link.';
  if (error instanceof ApiError) {
    if (error.status === 404)
      return 'This membership or invoice is unavailable.';
    if (error.status === 409)
      return 'Stripe needs to confirm the current membership state. Refresh status before trying again.';
    if (error.status === 429)
      return 'Billing requests are temporarily limited. Try again after the cooldown.';
    if (membershipChangePending(error))
      return 'Stripe is confirming this change. Check membership status before trying again.';
    if (error.status === 503)
      return 'Stripe billing is temporarily unavailable. Try again shortly.';
  }
  return messageFor(error);
}

export function membershipChangePending(error: unknown): boolean {
  return (
    error instanceof ApiError &&
    error.status === 503 &&
    error.problem?.code === 'billing_membership_pending'
  );
}

export function retryDelay(error: unknown, now = Date.now()): number {
  if (
    !(error instanceof ApiError) ||
    (error.status !== 429 && !membershipChangePending(error))
  )
    return 0;
  const header = error.retryAfter;
  const delay =
    header && /^\d+$/.test(header)
      ? Number(header) * 1000
      : Date.parse(header ?? '') - now;
  return Number.isFinite(delay) && delay > 0
    ? Math.min(delay, 2_147_483_647)
    : 0;
}
