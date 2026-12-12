import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { useAuth } from '@/features/auth/auth-context';
import { publicMembershipKey } from '@/features/membership/membership-queries';
import type {
  PublicPrice,
  PublicTier,
} from '@/features/membership/membership-api';
import { formatMoney } from '@/features/membership/money';
import { ApiError } from '@/shared/api/problem-details';
import { beginCheckout, isCheckoutId, redirectToCheckout } from './billing-api';
import { checkoutError } from './billing-errors';
import { useCheckoutAction } from './billing-queries';
import type { Membership } from './subscription-api';
import {
  membershipLabel,
  membershipNeedsPayment,
  pendingMembershipCheckout,
} from './billing-display';

export type SelectedOffer = {
  tier: PublicTier;
  price: PublicPrice & { tierPriceId: string };
};

export function PurchaseOffer({
  price,
  select,
  creatorSlug,
  membership,
  membershipLoading,
  membershipUnavailable,
  owner,
}: {
  price: PublicPrice;
  select: (price: SelectedOffer['price']) => void;
  creatorSlug: string;
  membership?: Membership;
  membershipLoading: boolean;
  membershipUnavailable: boolean;
  owner: boolean;
}) {
  const { state } = useAuth();
  if (owner) {
    return <p className="muted">You own this creator page.</p>;
  }
  if (membership) {
    const checkout = pendingMembershipCheckout(membership);
    const needsPayment = membershipNeedsPayment(membership);
    return (
      <div className="purchase-state">
        <p className="badge">
          {checkout
            ? 'Checkout pending'
            : needsPayment
              ? 'Payment recovery required'
              : membershipLabel(membership)}
        </p>
        <p className="muted">Membership tier: {membership.tierName}</p>
        <Link
          className="button button-outline"
          to={checkout ?? `/settings/memberships/${membership.id}`}
        >
          {checkout
            ? 'View checkout'
            : needsPayment
              ? 'Resolve payment issue'
              : 'Manage membership'}
        </Link>
      </div>
    );
  }
  if (!price.checkoutAvailable || !isCheckoutId(price.tierPriceId)) {
    return <p className="purchase-unavailable">Checkout unavailable.</p>;
  }
  if (state.status === 'guest') {
    return (
      <Link
        className="button button-primary"
        to="/login"
        state={{ callback: `/c/${creatorSlug}` }}
      >
        Sign in to join
      </Link>
    );
  }
  if (state.status === 'authenticated' && membershipUnavailable) {
    return (
      <Link className="button button-outline" to="/settings/memberships">
        Check your memberships
      </Link>
    );
  }
  if (state.status !== 'authenticated' || membershipLoading) {
    return (
      <p className="muted" role="status">
        Checking membership status…
      </p>
    );
  }
  const tierPriceId = price.tierPriceId;
  return (
    <Button
      className="button-primary"
      onClick={() => select({ ...price, tierPriceId })}
    >
      Join membership
    </Button>
  );
}

export function PurchaseConfirmation({
  offer,
  creatorName,
  creatorSlug,
  dismiss,
}: {
  offer: SelectedOffer;
  creatorName: string;
  creatorSlug: string;
  dismiss: () => void;
}) {
  const action = useCheckoutAction();
  const client = useQueryClient();
  const navigate = useNavigate();
  const [changed, setChanged] = useState(false);
  async function confirm() {
    if (changed) throw new Error('Review the updated offer before proceeding.');
    try {
      await action.run(
        (token) => beginCheckout(token, offer.price.tierPriceId),
        ({ status, url }) => {
          if (
            status.amountMinor !== offer.price.amountMinor ||
            status.currency !== offer.price.currency ||
            status.billingInterval !== offer.price.billingInterval ||
            status.creatorSlug !== creatorSlug
          ) {
            throw new ApiError(409, {
              type: 'about:blank',
              code: 'billing_price_unavailable',
            });
          }
          if (url) redirectToCheckout(url);
          else void navigate(`/checkout/success?checkoutId=${status.id}`);
        },
      );
    } catch (failure) {
      if (
        failure instanceof ApiError &&
        failure.problem?.code === 'billing_price_unavailable'
      ) {
        setChanged(true);
        void client.invalidateQueries({
          queryKey: [...publicMembershipKey, creatorSlug],
          exact: true,
        });
      }
      throw failure;
    }
  }
  const interval = offer.price.billingInterval === 'MONTHLY' ? 'month' : 'year';
  return (
    <ConfirmationDialog
      title="Confirm Sandbox membership"
      description={`Join ${creatorName}’s ${offer.tier.name} tier for ${formatMoney(offer.price)} (${offer.price.currency}) each ${interval}. This is recurring Stripe Sandbox billing. No real money is charged.`}
      confirmLabel="Continue to Stripe Checkout"
      confirmDisabled={action.coolingDown || changed}
      action={confirm}
      dismiss={dismiss}
      formatFailure={checkoutError}
    />
  );
}
