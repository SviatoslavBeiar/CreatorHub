import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  isCheckoutId,
  redirectToCheckout,
  resumeCheckout,
  updateCheckout,
  type Checkout,
  type CheckoutStatus,
} from '@/features/billing/billing-api';
import { checkoutError } from '@/features/billing/billing-errors';
import {
  billingCheckoutKey,
  billingHistoryKey,
  useCheckout,
  useCheckoutAction,
  usePurchaseHistory,
} from '@/features/billing/billing-queries';
import { formatMoney } from '@/features/membership/money';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import { billingReason } from '@/features/billing/billing-display';
import { Pagination } from '@/features/billing/subscription-ui';
import { postReadKey } from '@/features/post/post-queries';
import '@/styles/public-experience.css';

const dates = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});
const statusLabel: Record<CheckoutStatus, string> = {
  CREATING: 'Preparing checkout',
  OPEN: 'Checkout open',
  PROCESSING: 'Confirming payment',
  PAYMENT_CONFIRMED: 'Payment confirmed',
  EXPIRED: 'Checkout expired',
  FAILED: 'Checkout failed',
  REQUIRES_RECONCILIATION: 'Payment requires reconciliation',
};

function displayDate(value: string) {
  return <time dateTime={value}>{dates.format(new Date(value))}</time>;
}

function BillingTerms({
  checkout,
  amountLabel,
}: {
  checkout: Checkout;
  amountLabel?: string;
}) {
  return (
    <dl className="profile-details billing-terms">
      <div>
        <dt>Creator</dt>
        <dd>{checkout.creatorName}</dd>
      </div>
      <div>
        <dt>Membership tier</dt>
        <dd>{checkout.tierName}</dd>
      </div>
      <div>
        <dt>
          {amountLabel ??
            (checkout.status === 'PAYMENT_CONFIRMED'
              ? 'Initial payment'
              : 'Expected total')}
        </dt>
        <dd>
          {formatMoney(checkout)} ({checkout.currency})
        </dd>
      </div>
      <div>
        <dt>Billing interval</dt>
        <dd>{checkout.billingInterval === 'MONTHLY' ? 'Monthly' : 'Yearly'}</dd>
      </div>
      {checkout.paidAt && (
        <div>
          <dt>Paid at</dt>
          <dd>{displayDate(checkout.paidAt)}</dd>
        </div>
      )}
      {checkout.subscriptionStatus && (
        <div>
          <dt>Stripe subscription status</dt>
          <dd>{checkout.subscriptionStatus}</dd>
        </div>
      )}
    </dl>
  );
}

function CheckoutPanel({
  checkout,
  cancelled,
}: {
  checkout: Checkout;
  cancelled: boolean;
}) {
  const action = useCheckoutAction();
  const client = useQueryClient();
  const [expiring, setExpiring] = useState(false);
  const [error, setError] = useState('');
  const { userId } = action;
  useEffect(() => {
    if (checkout.status !== 'PAYMENT_CONFIRMED' || !userId) return;
    void client.invalidateQueries({ queryKey: billingHistoryKey(userId) });
    void client.invalidateQueries({ queryKey: postReadKey });
  }, [checkout.status, client, userId]);
  const terminal = ['PAYMENT_CONFIRMED', 'EXPIRED', 'FAILED'].includes(
    checkout.status,
  );

  async function accept(status: Checkout) {
    const key = billingCheckoutKey(action.userId, checkout.id);
    await client.cancelQueries({ queryKey: key, exact: true });
    if (!action.isCurrent()) return;
    client.setQueryData(key, status);
  }

  async function update(kind: 'refresh' | 'expire' | 'resume') {
    setError('');
    if (kind === 'resume') {
      await action.run(
        (token) => resumeCheckout(token, checkout.id),
        async ({ status, url }) => {
          if (url) redirectToCheckout(url);
          else await accept(status);
        },
      );
    } else
      await action.run(
        (token) => updateCheckout(token, checkout.id, kind),
        accept,
      );
  }

  return (
    <section className="surface checkout-panel" aria-label="Checkout status">
      <header className="page-heading">
        <p className="billing-provider">Stripe Sandbox</p>
        <h2 aria-live="polite">{statusLabel[checkout.status]}</h2>
      </header>
      {checkout.status === 'PAYMENT_CONFIRMED' ? (
        <FeedbackMessage>
          Your initial Sandbox payment is verified. CreatorHub checks your paid
          coverage when you open a premium post.
        </FeedbackMessage>
      ) : checkout.status === 'EXPIRED' || checkout.status === 'FAILED' ? (
        <p>
          This checkout can’t be resumed. Return to the creator page to see
          current membership offers.
        </p>
      ) : !terminal ? (
        <p>
          {cancelled && checkout.status === 'OPEN'
            ? 'You left Stripe Checkout. This session may still accept payment.'
            : 'CreatorHub checks Stripe before confirming the initial payment.'}
        </p>
      ) : null}
      <BillingTerms checkout={checkout} />
      {action.busy && (
        <p className="muted" role="status">
          Contacting Stripe…
        </p>
      )}
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      {action.coolingDown && (
        <FeedbackMessage>
          Stripe refresh is temporarily limited. Try again shortly.
        </FeedbackMessage>
      )}
      <div className="button-row">
        {!terminal && (
          <Button
            className="button-outline"
            disabled={action.busy || action.coolingDown}
            onClick={() =>
              void update('refresh').catch((failure) =>
                setError(checkoutError(failure)),
              )
            }
          >
            Refresh status
          </Button>
        )}
        {checkout.status === 'OPEN' && (
          <>
            <Button
              className="button-primary"
              disabled={action.busy || action.coolingDown}
              onClick={() =>
                void update('resume').catch((failure) =>
                  setError(checkoutError(failure)),
                )
              }
            >
              Resume checkout
            </Button>
            <Button
              className="button-outline"
              disabled={action.busy || action.coolingDown}
              onClick={() => setExpiring(true)}
            >
              Expire checkout
            </Button>
          </>
        )}
        <Link className="text-link" to={`/c/${checkout.creatorSlug}`}>
          Back to creator
        </Link>
        {checkout.status === 'PAYMENT_CONFIRMED' && (
          <Link className="text-link" to={`/c/${checkout.creatorSlug}/posts`}>
            Browse creator posts
          </Link>
        )}
        <Link className="text-link" to="/settings/payments">
          Payment history
        </Link>
      </div>
      {expiring && (
        <ConfirmationDialog
          title="Expire open checkout?"
          description="Stripe will confirm that the session can no longer accept payment. An already completed payment will remain in your history."
          confirmLabel="Expire checkout"
          confirmDisabled={action.coolingDown}
          dismiss={() => setExpiring(false)}
          action={() => update('expire')}
          formatFailure={checkoutError}
        />
      )}
    </section>
  );
}

function CheckoutResult({ id, cancelled }: { id: string; cancelled: boolean }) {
  const query = useCheckout(id);
  return (
    <ProfileQueryData
      query={query}
      loading="Checking your Stripe Checkout status…"
      formatFailure={checkoutError}
    >
      {(checkout) => (
        <CheckoutPanel checkout={checkout} cancelled={cancelled} />
      )}
    </ProfileQueryData>
  );
}

function CheckoutPage({ cancelled = false }: { cancelled?: boolean }) {
  const [params] = useSearchParams();
  const id = params.get('checkoutId');
  return (
    <div className="page-stack billing-workspace">
      <header className="page-heading">
        <h1>{cancelled ? 'Left Stripe Checkout' : 'Stripe Checkout return'}</h1>
      </header>
      {isCheckoutId(id) ? (
        <CheckoutResult key={id} id={id} cancelled={cancelled} />
      ) : (
        <section className="surface">
          <FeedbackMessage error>
            This checkout reference is unavailable.
          </FeedbackMessage>
          <Link className="text-link" to="/settings/payments">
            Payment history
          </Link>
        </section>
      )}
    </div>
  );
}

export function CheckoutSuccessPage() {
  return <CheckoutPage />;
}

export function CheckoutCancelPage() {
  return <CheckoutPage cancelled />;
}

export function PaymentsPage() {
  const [page, setPage] = useState(0);
  const history = usePurchaseHistory(page);
  return (
    <div className="page-stack billing-workspace">
      <header className="page-heading">
        <h1>Payment history</h1>
        <p>Verified initial payments and renewals from Stripe Sandbox.</p>
        <Link
          className="button button-outline justify-self-start"
          to="/settings/memberships"
        >
          My memberships
        </Link>
      </header>
      <ProfileQueryData
        query={history}
        loading="Loading your payments…"
        formatFailure={checkoutError}
      >
        {({ items, page, size, total }) => (
          <>
            {items.length > 0 ? (
              <div className="membership-cards">
                {items.map((entry) => (
                  <article
                    key={entry.id}
                    className="surface billing-history-card"
                  >
                    <header>
                      <h2>{entry.tierName}</h2>
                      <p className="badge">{statusLabel[entry.status]}</p>
                    </header>
                    <BillingTerms
                      checkout={entry}
                      amountLabel={billingReason(
                        entry.billingReason ?? 'subscription_create',
                      )}
                    />
                    <Link className="text-link" to={`/c/${entry.creatorSlug}`}>
                      View creator
                    </Link>
                    {entry.membershipId && (
                      <Link
                        className="text-link"
                        to={`/settings/memberships/${entry.membershipId}#membership-invoices`}
                      >
                        View membership invoices
                      </Link>
                    )}
                    {entry.checkoutId && (
                      <Link
                        className="text-link"
                        to={`/checkout/success?checkoutId=${entry.checkoutId}`}
                      >
                        View checkout status
                      </Link>
                    )}
                  </article>
                ))}
              </div>
            ) : (
              <section className="creator-results-empty">
                <h2>No confirmed Sandbox payments yet.</h2>
                <p>Verified initial payments and renewals will appear here.</p>
              </section>
            )}
            <Pagination
              page={page}
              size={size}
              total={total}
              label="Payment history pages"
              onChange={setPage}
            />
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}
