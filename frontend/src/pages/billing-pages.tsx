import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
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
  type HistoryKind,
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

function BillingTerms({ checkout }: { checkout: Checkout }) {
  return (
    <dl className="profile-details">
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
          {checkout.status === 'PAYMENT_CONFIRMED'
            ? 'Initial payment'
            : 'Expected total'}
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
  const terminal = ['PAYMENT_CONFIRMED', 'EXPIRED', 'FAILED'].includes(
    checkout.status,
  );

  async function accept(status: Checkout) {
    const key = billingCheckoutKey(action.userId, checkout.id);
    await client.cancelQueries({ queryKey: key, exact: true });
    if (!action.isCurrent()) return;
    client.setQueryData(key, status);
    if (status.status === 'PAYMENT_CONFIRMED') {
      void client.invalidateQueries({
        queryKey: billingHistoryKey(action.userId),
      });
    }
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
    <section className="surface" aria-label="Checkout status">
      <header className="page-heading">
        <h2>{statusLabel[checkout.status]}</h2>
        <p className="muted">Stripe Sandbox</p>
      </header>
      {checkout.status === 'PAYMENT_CONFIRMED' ? (
        <FeedbackMessage>
          Your initial Sandbox payment is verified. Premium content access will
          be available in a later release.
        </FeedbackMessage>
      ) : !terminal ? (
        <p>
          {cancelled && checkout.status === 'OPEN'
            ? 'You left Stripe Checkout. This session may still accept payment.'
            : 'CreatorHub checks Stripe before confirming the initial payment.'}
        </p>
      ) : null}
      <BillingTerms checkout={checkout} />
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
        <Link to={`/c/${checkout.creatorSlug}`}>Back to creator</Link>
        <Link to="/settings/payments">Payment history</Link>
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
    <div className="page-stack">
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
          <Link to="/settings/payments">Payment history</Link>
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

function HistoryPage({ kind }: { kind: HistoryKind }) {
  const [page, setPage] = useState(0);
  const history = usePurchaseHistory(kind, page);
  const isPayments = kind === 'payments';
  return (
    <div className="page-stack">
      <header className="page-heading">
        <h1>{isPayments ? 'Payment history' : 'Purchased memberships'}</h1>
        <p>
          These are verified initial Stripe Sandbox purchases. Subscription
          management and premium content access are planned.
        </p>
      </header>
      <ProfileQueryData
        query={history}
        loading={
          isPayments ? 'Loading your payments…' : 'Loading your memberships…'
        }
        formatFailure={checkoutError}
      >
        {({ items, page, size, total }) => (
          <>
            {items.length > 0 ? (
              <div className="membership-cards">
                {items.map((entry) => (
                  <article key={entry.id} className="surface">
                    <h2>{entry.tierName}</h2>
                    <p className="badge">{statusLabel[entry.status]}</p>
                    <BillingTerms checkout={entry} />
                    <Link to={`/c/${entry.creatorSlug}`}>View creator</Link>
                    {entry.checkoutId && (
                      <Link
                        to={`/checkout/success?checkoutId=${entry.checkoutId}`}
                      >
                        View checkout status
                      </Link>
                    )}
                  </article>
                ))}
              </div>
            ) : (
              <section className="surface">
                <p>
                  {isPayments
                    ? 'No confirmed Sandbox payments yet.'
                    : 'No purchased Sandbox memberships yet.'}
                </p>
              </section>
            )}
            {(page > 0 || total > size) && (
              <nav aria-label="Purchase history pages" className="button-row">
                <Button
                  className="button-outline"
                  disabled={page === 0}
                  onClick={() => setPage(page - 1)}
                >
                  Previous
                </Button>
                <span>Page {page + 1}</span>
                <Button
                  className="button-outline"
                  disabled={(page + 1) * size >= total}
                  onClick={() => setPage(page + 1)}
                >
                  Next
                </Button>
              </nav>
            )}
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}

export function PaymentsPage() {
  return <HistoryPage kind="payments" />;
}

export function PurchasedMembershipsPage() {
  return <HistoryPage kind="memberships" />;
}
