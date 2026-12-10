import { useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import { isCheckoutId } from '@/features/billing/billing-api';
import {
  membershipChangePending,
  subscriptionError,
} from '@/features/billing/billing-errors';
import {
  membershipIsHistorical,
  membershipLabel,
  membershipNeedsPayment,
} from '@/features/billing/billing-display';
import { useCheckoutAction } from '@/features/billing/billing-queries';
import {
  createPortalSession,
  redirectToPortal,
  updateMembership,
  type Membership,
  type SubscriptionAction,
} from '@/features/billing/subscription-api';
import {
  membershipInvoicesKey,
  membershipKey,
  membershipListKey,
  useInvoices,
  useMembership,
  useMemberships,
} from '@/features/billing/subscription-queries';
import {
  BillingDate,
  InvoiceSummary,
  MembershipCreatorAvatar,
  MembershipSummary,
  MembershipSyncNotice,
  MembershipTerms,
  Pagination,
} from '@/features/billing/subscription-ui';
import { formatMoney } from '@/features/membership/money';
import { postReadKey } from '@/features/post/post-queries';
import { ProfileQueryData } from '@/features/profile/profile-ui';

function BillingPortalButton() {
  const action = useCheckoutAction();
  const [error, setError] = useState('');
  async function openPortal() {
    setError('');
    try {
      await action.run(createPortalSession, redirectToPortal);
    } catch (failure) {
      setError(subscriptionError(failure));
    }
  }
  return (
    <>
      <Button
        className="button-outline"
        disabled={action.busy || action.coolingDown}
        onClick={() => void openPortal()}
      >
        {action.busy ? 'Opening Billing Portal…' : 'Manage payment method'}
      </Button>
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
    </>
  );
}

function MembershipGroup({
  entries,
  title,
}: {
  entries: Membership[];
  title: string;
}) {
  if (!entries.length) return null;
  return (
    <section className="page-stack" aria-label={title}>
      <h2>{title}</h2>
      <div className="membership-cards">
        {entries.map((entry) => (
          <MembershipSummary key={entry.id} membership={entry} />
        ))}
      </div>
    </section>
  );
}

function Memberships({ portalReturn = false }: { portalReturn?: boolean }) {
  const [page, setPage] = useState(0);
  const memberships = useMemberships(page);
  return (
    <div className="page-stack">
      <header className="page-heading">
        <h1>My memberships</h1>
        <p>
          Manage your Stripe Sandbox memberships and review your billing
          history.
        </p>
        <Link to="/settings/payments">Payment history</Link>
      </header>
      {portalReturn && (
        <FeedbackMessage>
          Returned from Stripe. Billing changes are shown here after Stripe
          confirms them.
        </FeedbackMessage>
      )}
      <ProfileQueryData
        query={memberships}
        loading="Loading your memberships…"
        formatFailure={subscriptionError}
      >
        {({ items, page, size, total }) => (
          <>
            {items.length > 0 ? (
              <>
                <div className="button-row">
                  <BillingPortalButton />
                </div>
                <MembershipGroup
                  entries={items.filter(
                    (entry) => !membershipIsHistorical(entry),
                  )}
                  title="Current memberships"
                />
                <MembershipGroup
                  entries={items.filter(membershipIsHistorical)}
                  title="Past memberships"
                />
              </>
            ) : (
              <p className="surface">No purchased Sandbox memberships yet.</p>
            )}
            <Pagination
              page={page}
              size={size}
              total={total}
              label="Membership pages"
              onChange={setPage}
            />
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}

export function PurchasedMembershipsPage() {
  return <Memberships />;
}

export function BillingPortalReturnPage() {
  return <Memberships portalReturn />;
}

function MembershipInvoices({ id }: { id: string }) {
  const [page, setPage] = useState(0);
  const invoices = useInvoices(id, page);
  return (
    <section
      id="membership-invoices"
      className="page-stack"
      aria-label="Invoice history"
    >
      <h2>Invoice history</h2>
      <ProfileQueryData
        query={invoices}
        loading="Loading invoices…"
        formatFailure={subscriptionError}
      >
        {({ items, page, size, total }) => (
          <>
            {items.length ? (
              <div className="membership-cards">
                {items.map((invoice) => (
                  <InvoiceSummary key={invoice.id} invoice={invoice} />
                ))}
              </div>
            ) : (
              <p className="surface">
                No invoices are available for this membership.
              </p>
            )}
            <Pagination
              page={page}
              size={size}
              total={total}
              label="Invoice pages"
              onChange={setPage}
            />
          </>
        )}
      </ProfileQueryData>
    </section>
  );
}

function MembershipManagement({ membership }: { membership: Membership }) {
  const id = membership.id;
  const client = useQueryClient();
  const action = useCheckoutAction();
  const [confirmation, setConfirmation] = useState<'cancel' | 'resume'>();
  const [error, setError] = useState('');
  const [feedback, setFeedback] = useState('');
  const disabled = action.busy || action.coolingDown;

  async function update(kind: SubscriptionAction) {
    setError('');
    setFeedback('');
    await action.run(
      (token) => updateMembership(token, id, kind),
      async (confirmed) => {
        const key = membershipKey(action.userId, id);
        await client.cancelQueries({ queryKey: key, exact: true });
        if (!action.isCurrent()) return;
        client.setQueryData(key, confirmed);
        void client.invalidateQueries({ queryKey: postReadKey });
        void client.invalidateQueries({
          queryKey: membershipListKey(action.userId),
        });
        void client.invalidateQueries({
          queryKey: membershipInvoicesKey(action.userId, id),
        });
        if (confirmed.syncStatus === 'SYNCED') {
          setFeedback(
            kind === 'cancel' && confirmed.cancelAtPeriodEnd
              ? 'Cancellation scheduled.'
              : kind === 'resume' &&
                  !confirmed.cancelAtPeriodEnd &&
                  !membershipIsHistorical(confirmed)
                ? 'Scheduled cancellation removed.'
                : 'Membership status updated.',
          );
        }
      },
    );
  }

  return (
    <>
      <section className="surface" aria-label="Membership details">
        <header className="page-heading">
          <MembershipCreatorAvatar membership={membership} />
          <h1>{membership.tierName}</h1>
          <Link to={`/c/${membership.creatorSlug}`}>
            {membership.creatorName}
          </Link>
          <span className="badge">{membershipLabel(membership)}</span>
        </header>
        <MembershipTerms membership={membership} />
        <MembershipSyncNotice membership={membership} />
        {membershipNeedsPayment(membership) && (
          <FeedbackMessage error>
            A membership payment needs attention. Review the invoice and update
            your payment method if needed. Stripe will confirm recovery.
          </FeedbackMessage>
        )}
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
        {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
        {action.coolingDown && (
          <FeedbackMessage>
            Try again after the billing cooldown.
          </FeedbackMessage>
        )}
        <div className="button-row">
          <Button
            className="button-outline"
            disabled={disabled}
            onClick={() =>
              void update('refresh').catch((failure) =>
                setError(subscriptionError(failure)),
              )
            }
          >
            Refresh status
          </Button>
          {membership.canCancel && (
            <Button
              className="button-outline"
              disabled={disabled}
              onClick={() => setConfirmation('cancel')}
            >
              Cancel membership
            </Button>
          )}
          {membership.canResume && (
            <Button
              className="button-primary"
              disabled={disabled}
              onClick={() => setConfirmation('resume')}
            >
              Resume membership
            </Button>
          )}
          {!membershipIsHistorical(membership) && <BillingPortalButton />}
        </div>
        {membership.lastSyncedAt && (
          <p className="muted">
            Last confirmed <BillingDate value={membership.lastSyncedAt} />
          </p>
        )}
      </section>
      {confirmation && (
        <ConfirmationDialog
          title={
            confirmation === 'cancel'
              ? 'Schedule membership cancellation?'
              : 'Resume membership?'
          }
          description={
            confirmation === 'cancel'
              ? `End the ${membership.tierName} membership with ${membership.creatorName} at the end of its current billing period. Stripe will confirm the effective date when you submit. Renewal stops after the scheduled cancellation takes effect.`
              : `Keep the ${membership.tierName} membership with ${membership.creatorName} and remove its scheduled cancellation. Stripe can resume recurring billing under the original terms.`
          }
          confirmLabel={
            confirmation === 'cancel'
              ? 'Schedule cancellation'
              : 'Resume membership'
          }
          confirmDisabled={disabled}
          action={async () => {
            try {
              await update(confirmation);
            } catch (failure) {
              if (!membershipChangePending(failure)) throw failure;
              const key = membershipKey(action.userId, id);
              await client.invalidateQueries({ queryKey: key, exact: true });
              if (!action.isCurrent()) return;
              void client.invalidateQueries({ queryKey: postReadKey });
              const current = client.getQueryData<Membership>(key);
              const confirmed =
                current?.syncStatus === 'SYNCED' &&
                !membershipIsHistorical(current) &&
                current.cancelAtPeriodEnd === (confirmation === 'cancel');
              setFeedback(
                confirmed
                  ? confirmation === 'cancel'
                    ? 'Cancellation scheduled.'
                    : 'Scheduled cancellation removed.'
                  : subscriptionError(failure),
              );
            }
          }}
          dismiss={() => setConfirmation(undefined)}
          formatFailure={subscriptionError}
        >
          <p>
            Subscribed price {formatMoney(membership)}{' '}
            {membership.billingInterval === 'MONTHLY'
              ? 'per month'
              : 'per year'}
          </p>
          {confirmation === 'cancel' && (
            <p>
              Current period ends{' '}
              <BillingDate value={membership.billingPeriodEnd} />
            </p>
          )}
          {membership.verifiedPaidThrough && (
            <p>
              Verified paid through{' '}
              <BillingDate value={membership.verifiedPaidThrough} />
            </p>
          )}
        </ConfirmationDialog>
      )}
    </>
  );
}

function MembershipDetail({ id }: { id: string }) {
  const membership = useMembership(id);
  return (
    <ProfileQueryData
      query={membership}
      loading="Loading membership details…"
      formatFailure={subscriptionError}
    >
      {(entry) => (
        <>
          <MembershipManagement membership={entry} />
          <MembershipInvoices id={id} />
        </>
      )}
    </ProfileQueryData>
  );
}

export function MembershipDetailsPage() {
  const { membershipId } = useParams();
  return (
    <div className="page-stack">
      <nav className="button-row" aria-label="Billing navigation">
        <Link to="/settings/memberships">My memberships</Link>
        <Link to="/settings/payments">Payment history</Link>
      </nav>
      {isCheckoutId(membershipId) ? (
        <MembershipDetail key={membershipId} id={membershipId} />
      ) : (
        <FeedbackMessage error>
          This membership reference is unavailable.
        </FeedbackMessage>
      )}
    </div>
  );
}
