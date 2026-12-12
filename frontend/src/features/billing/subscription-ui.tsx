import { Link } from 'react-router';
import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { ProfileImageView } from '@/components/profile-image-view';
import { formatMoney } from '@/features/membership/money';
import type { Invoice, Membership } from './subscription-api';
import {
  billingReason,
  membershipIsHistorical,
  membershipLabel,
  membershipNeedsPayment,
} from './billing-display';
import '@/styles/public-experience.css';

const dates = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});

export function BillingDate({ value: date }: { value: string | null }) {
  return date ? (
    <time dateTime={date}>{dates.format(new Date(date))}</time>
  ) : (
    'Unavailable'
  );
}

function invoiceLabel(status: string, paymentState: string | null) {
  switch (status) {
    case 'paid':
      return paymentState === 'PAID' ? 'Paid' : 'Payment verification pending';
    case 'open':
      return 'Outstanding';
    case 'draft':
      return 'Draft';
    case 'void':
      return 'Void';
    case 'uncollectible':
      return 'Uncollectible';
    default:
      return 'Unavailable';
  }
}

export function MembershipSummary({ membership }: { membership: Membership }) {
  const failure = membershipNeedsPayment(membership);
  return (
    <article
      className="surface member-subscription-card"
      aria-label={`${membership.tierName} at ${membership.creatorName}`}
    >
      <header className="page-heading">
        <MembershipCreatorAvatar membership={membership} />
        <h3>{membership.tierName}</h3>
        <p>{membership.creatorName}</p>
        <span className="badge">{membershipLabel(membership)}</span>
      </header>
      <MembershipTerms membership={membership} />
      <MembershipSyncNotice membership={membership} />
      {failure && (
        <p className="purchase-unavailable">
          Payment recovery available. Open this membership to review billing.
        </p>
      )}
      <div className="button-row">
        <Link
          className="button button-outline"
          to={`/settings/memberships/${membership.id}`}
        >
          Manage membership
        </Link>
        <Link className="text-link" to={`/c/${membership.creatorSlug}`}>
          View creator
        </Link>
      </div>
    </article>
  );
}

export function MembershipCreatorAvatar({
  membership,
}: {
  membership: Membership;
}) {
  if (!membership.creatorAvatarUrl) return null;
  return (
    <ProfileImageView
      url={membership.creatorAvatarUrl}
      purpose="avatar"
      name={membership.creatorName}
      context="Creator"
      decorative
    />
  );
}

export function MembershipTerms({ membership }: { membership: Membership }) {
  return (
    <dl className="profile-details">
      <div>
        <dt>Subscribed price</dt>
        <dd>
          {formatMoney(membership)} ({membership.currency}) ·{' '}
          {membership.billingInterval === 'MONTHLY' ? 'Monthly' : 'Yearly'}
        </dd>
      </div>
      <div>
        <dt>Subscription started</dt>
        <dd>
          <BillingDate value={membership.subscriptionStartedAt} />
        </dd>
      </div>
      <div>
        <dt>Current billing period</dt>
        <dd>
          {membership.billingPeriodStart && membership.billingPeriodEnd ? (
            <>
              <BillingDate value={membership.billingPeriodStart} /> –{' '}
              <BillingDate value={membership.billingPeriodEnd} />
            </>
          ) : (
            'Unavailable'
          )}
        </dd>
      </div>
      <div>
        <dt>Verified paid through</dt>
        <dd>
          <BillingDate value={membership.verifiedPaidThrough} />
        </dd>
      </div>
      {!membershipIsHistorical(membership) && !membership.cancelAtPeriodEnd && (
        <div>
          <dt>Next expected bill</dt>
          <dd>
            <BillingDate value={membership.nextBillingAt} />
          </dd>
        </div>
      )}
      {membership.cancelAtPeriodEnd && (
        <div>
          <dt>Cancellation effective</dt>
          <dd>
            <BillingDate value={membership.cancelAt} />
          </dd>
        </div>
      )}
      {membership.endedAt && (
        <div>
          <dt>Ended</dt>
          <dd>
            <BillingDate value={membership.endedAt} />
          </dd>
        </div>
      )}
      {membership.latestInvoiceStatus && (
        <div>
          <dt>Latest invoice</dt>
          <dd>
            {invoiceLabel(
              membership.latestInvoiceStatus,
              membership.latestInvoicePaymentState,
            )}
          </dd>
        </div>
      )}
    </dl>
  );
}

export function MembershipSyncNotice({
  membership,
}: {
  membership: Membership;
}) {
  if (membership.syncStatus === 'MISMATCH') {
    return (
      <FeedbackMessage error>
        Stripe billing details require reconciliation. Check the current status
        before making changes.
      </FeedbackMessage>
    );
  }
  if (membership.syncStatus === 'UNAVAILABLE') {
    return (
      <FeedbackMessage error>
        Stripe synchronization is temporarily unavailable. The results shown
        reflect the last confirmed state.
      </FeedbackMessage>
    );
  }
  if (membership.syncStatus === 'PENDING') {
    return (
      <FeedbackMessage>
        Billing details are waiting for confirmation from Stripe.
      </FeedbackMessage>
    );
  }
  return null;
}

export function Pagination({
  page,
  size,
  total,
  label,
  onChange,
}: {
  page: number;
  size: number;
  total: number;
  label: string;
  onChange: (page: number) => void;
}) {
  if (page === 0 && total <= size) return null;
  return (
    <nav aria-label={label} className="button-row">
      <Button
        className="button-outline"
        disabled={page === 0}
        onClick={() => onChange(page - 1)}
      >
        Previous
      </Button>
      <span>Page {page + 1}</span>
      <Button
        className="button-outline"
        disabled={(page + 1) * size >= total}
        onClick={() => onChange(page + 1)}
      >
        Next
      </Button>
    </nav>
  );
}

export function InvoiceSummary({ invoice }: { invoice: Invoice }) {
  const money = (amountMinor: number) =>
    formatMoney({ currency: invoice.currency, amountMinor });
  return (
    <article className="surface">
      <header className="page-heading">
        <h3>{billingReason(invoice.billingReason)}</h3>
        <span className="badge">
          {invoiceLabel(invoice.status, invoice.paymentState)}
        </span>
        {invoice.paymentState === 'FAILED' && <p>Payment failed</p>}
      </header>
      <dl className="profile-details">
        <div>
          <dt>Currency</dt>
          <dd>{invoice.currency}</dd>
        </div>
        <div>
          <dt>Amount due</dt>
          <dd>{money(invoice.amountDueMinor)}</dd>
        </div>
        <div>
          <dt>Amount paid</dt>
          <dd>{money(invoice.amountPaidMinor)}</dd>
        </div>
        <div>
          <dt>Outstanding balance</dt>
          <dd>{money(invoice.amountRemainingMinor)}</dd>
        </div>
        <div>
          <dt>Issued</dt>
          <dd>
            <BillingDate value={invoice.createdAt} />
          </dd>
        </div>
        {invoice.paidAt && (
          <div>
            <dt>Paid at</dt>
            <dd>
              <BillingDate value={invoice.paidAt} />
            </dd>
          </div>
        )}
        {invoice.periodStart && invoice.periodEnd && (
          <div>
            <dt>Service period</dt>
            <dd>
              <BillingDate value={invoice.periodStart} /> –{' '}
              <BillingDate value={invoice.periodEnd} />
            </dd>
          </div>
        )}
        {invoice.nextPaymentAttempt && (
          <div>
            <dt>Next payment attempt</dt>
            <dd>
              <BillingDate value={invoice.nextPaymentAttempt} />
            </dd>
          </div>
        )}
      </dl>
    </article>
  );
}
