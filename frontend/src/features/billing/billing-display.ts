import type { Membership } from './subscription-api';

export function membershipIsHistorical(membership: Membership) {
  return ['canceled', 'incomplete_expired'].includes(
    membership.subscriptionStatus ?? '',
  );
}

export function membershipNeedsPayment(membership: Membership) {
  return (
    ['past_due', 'unpaid'].includes(membership.subscriptionStatus ?? '') ||
    membership.latestInvoicePaymentState === 'FAILED'
  );
}

export function pendingMembershipCheckout(membership: Membership) {
  return membership.checkoutId &&
    ['CREATING', 'OPEN', 'PROCESSING', 'REQUIRES_RECONCILIATION'].includes(
      membership.status,
    )
    ? `/checkout/success?checkoutId=${membership.checkoutId}`
    : undefined;
}

export function membershipLabel(membership: Membership) {
  switch (membership.subscriptionStatus) {
    case 'canceled':
      return 'Canceled';
    case 'incomplete_expired':
      return 'Expired';
    case 'incomplete':
      return 'Payment pending';
  }
  if (membership.syncStatus === 'MISMATCH') return 'Requires reconciliation';
  if (membership.cancelAtPeriodEnd) return 'Cancellation scheduled';
  switch (membership.subscriptionStatus) {
    case 'active':
      return 'Active membership';
    case 'trialing':
      return 'Trialing';
    case 'past_due':
      return 'Past due';
    case 'unpaid':
      return 'Unpaid';
    case 'paused':
      return 'Paused';
    default:
      return 'Status unavailable';
  }
}

export function billingReason(reason?: string | null) {
  if (reason === 'subscription_create') return 'Initial payment';
  if (reason === 'subscription_cycle') return 'Renewal';
  return 'Membership billing';
}
