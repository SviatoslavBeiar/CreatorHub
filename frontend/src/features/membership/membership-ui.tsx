import { useId, useState, type ReactNode } from 'react';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import { useAuth } from '@/features/auth/auth-context';
import {
  PurchaseConfirmation,
  PurchaseOffer,
  type SelectedOffer,
} from '@/features/billing/purchase-offer';
import { useMemberships } from '@/features/billing/subscription-queries';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import { ApiError } from '@/shared/api/problem-details';
import {
  lifecycle,
  remove,
  type BillingInterval,
  type LifecycleAction,
  type PublicTier,
  type Tier,
} from './membership-api';
import { membershipError } from './membership-errors';
import { useMembershipWrite, usePublicMemberships } from './membership-queries';
import { formatMoney } from './money';

export function TierStatusBadge({ status }: { status: Tier['status'] }) {
  const label = {
    DRAFT: 'Draft',
    PUBLISHED: 'Published',
    ARCHIVED: 'Archived',
  }[status];
  return (
    <span className="badge membership-status" data-status={status}>
      {label}
    </span>
  );
}

export function MembershipCard({
  tier,
  interval,
  purchase,
}: {
  tier: PublicTier;
  interval: BillingInterval;
  purchase?: (
    tier: PublicTier,
    price: NonNullable<PublicTier['monthlyPrice']>,
  ) => ReactNode;
}) {
  const price = interval === 'MONTHLY' ? tier.monthlyPrice : tier.yearlyPrice;
  const label = interval === 'MONTHLY' ? 'Monthly' : 'Annual';
  return (
    <article className="membership-card">
      <header>
        <h3>{tier.name}</h3>
        {tier.description && <p className="muted">{tier.description}</p>}
      </header>
      <div className="membership-rate">
        {price ? (
          <>
            <p>
              <strong>{formatMoney(price)}</strong>{' '}
              <span className="muted">
                {interval === 'MONTHLY' ? 'per month' : 'per year'}
              </span>
            </p>
            {interval === 'YEARLY' && tier.annualSavingsPercent !== null && (
              <span className="badge">
                Save {tier.annualSavingsPercent}% versus monthly
              </span>
            )}
          </>
        ) : (
          <p className="muted">{label} pricing is unavailable.</p>
        )}
      </div>
      {tier.benefits.length > 0 && (
        <ul className="membership-benefits" aria-label="Tier benefits">
          {tier.benefits.map((benefit, index) => (
            <li key={`${index}-${benefit}`}>{benefit}</li>
          ))}
        </ul>
      )}
      {price && purchase?.(tier, price)}
    </article>
  );
}

export function MembershipCards({
  tiers,
  purchase,
}: {
  tiers: PublicTier[];
  purchase?: Parameters<typeof MembershipCard>[0]['purchase'];
}) {
  const [selected, setSelected] = useState<BillingInterval>('MONTHLY');
  const hasMonthly = tiers.some((tier) => tier.monthlyPrice !== null);
  const hasAnnual = tiers.some((tier) => tier.yearlyPrice !== null);
  const interval =
    hasMonthly && hasAnnual ? selected : hasAnnual ? 'YEARLY' : 'MONTHLY';
  return (
    <>
      {hasMonthly && hasAnnual && (
        <div
          className="membership-interval"
          role="group"
          aria-label="Billing interval"
        >
          {(['MONTHLY', 'YEARLY'] as const).map((value) => (
            <Button
              key={value}
              className="button-outline"
              aria-pressed={interval === value}
              onClick={() => setSelected(value)}
            >
              {value === 'MONTHLY' ? 'Monthly' : 'Annual'}
            </Button>
          ))}
        </div>
      )}
      <div className="membership-cards">
        {tiers.map((tier) => (
          <MembershipCard
            key={tier.id}
            tier={tier}
            interval={interval}
            purchase={purchase}
          />
        ))}
      </div>
    </>
  );
}

export function PublicMembershipSection({
  slug,
  creatorName,
  owner,
}: {
  slug: string;
  creatorName: string;
  owner: boolean;
}) {
  const query = usePublicMemberships(slug);
  const { state } = useAuth();
  const title = useId();
  const [offer, setOffer] = useState<SelectedOffer>();
  const billing = useMemberships(
    0,
    slug,
    Boolean(query.data?.length) && !owner,
  );
  const membership = billing.data?.items[0];
  const checkoutUnavailable =
    query.isSuccess &&
    query.data.length > 0 &&
    !owner &&
    !membership &&
    (state.status === 'guest' || billing.isFetched) &&
    !query.data.some(
      (tier) =>
        tier.monthlyPrice?.checkoutAvailable ||
        tier.yearlyPrice?.checkoutAvailable,
    );
  if (
    query.error instanceof ApiError &&
    [401, 403, 404].includes(query.error.status)
  )
    return null;
  return (
    <section
      className="surface"
      id="creator-memberships"
      aria-labelledby={title}
    >
      <div className="page-heading">
        <h2 id={title}>Memberships</h2>
        {checkoutUnavailable && (
          <p>Membership purchases are not available yet.</p>
        )}
      </div>
      <ProfileQueryData
        query={query}
        loading="Loading memberships…"
        formatFailure={membershipError}
      >
        {(tiers) =>
          tiers.length > 0 ? (
            <MembershipCards
              tiers={tiers}
              purchase={(tier, price) => (
                <PurchaseOffer
                  price={price}
                  select={(selected) => setOffer({ tier, price: selected })}
                  creatorSlug={slug}
                  owner={owner}
                  membership={membership}
                  membershipUnavailable={billing.isError}
                  membershipLoading={billing.isPending}
                />
              )}
            />
          ) : (
            <p className="muted">No published memberships yet.</p>
          )
        }
      </ProfileQueryData>
      {offer && (
        <PurchaseConfirmation
          offer={offer}
          creatorName={creatorName}
          creatorSlug={slug}
          dismiss={() => setOffer(undefined)}
        />
      )}
    </section>
  );
}

export function TierReadiness({ tier }: { tier: Tier }) {
  return (
    <section className="surface" aria-label="Publication checklist">
      <h2>Publication checklist</h2>
      {tier.status === 'ARCHIVED' ? (
        <p>This tier is archived. Its history remains available.</p>
      ) : tier.readiness.length === 0 ? (
        <p>This tier is ready to publish.</p>
      ) : (
        <ul className="membership-benefits">
          {tier.readiness.map((item) => (
            <li key={item}>{item}</li>
          ))}
        </ul>
      )}
    </section>
  );
}

const lifecycleLabels = {
  publish: [
    'Publish tier',
    'This tier will appear when your creator page is public. Purchases remain unavailable.',
    'Tier published.',
  ],
  unpublish: [
    'Withdraw tier',
    'This tier will become a private draft. Price history and benefits will be preserved.',
    'Tier withdrawn.',
  ],
  archive: [
    'Archive tier',
    'This permanently retires the tier’s current offers and preserves its history.',
    'Tier archived.',
  ],
  delete: [
    'Delete draft',
    'This removes the draft and its benefits permanently.',
    'Draft deleted.',
  ],
} as const;
type Action = LifecycleAction | 'delete';

export function TierActions({
  tier,
  deletable = false,
  onDelete,
}: {
  tier: Tier;
  deletable?: boolean;
  onDelete?: () => void;
}) {
  const [action, setAction] = useState<Action>();
  const [feedback, setFeedback] = useState('');
  const write = useMembershipWrite((token, requested: Action) =>
    requested === 'delete'
      ? remove(token, tier.id)
      : lifecycle(token, tier.id, requested),
  );
  const publication = tier.status === 'PUBLISHED' ? 'unpublish' : 'publish';
  const active = tier.status !== 'ARCHIVED';
  return (
    <>
      {active && (
        <div className="button-row">
          <Button
            className={
              publication === 'publish' ? 'button-primary' : 'button-outline'
            }
            disabled={
              write.isPending ||
              (publication === 'publish' && tier.readiness.length > 0)
            }
            onClick={() => setAction(publication)}
          >
            {lifecycleLabels[publication][0]}
          </Button>
          <Button
            className="button-outline"
            disabled={write.isPending}
            onClick={() => setAction('archive')}
          >
            Archive tier
          </Button>
          {deletable && (
            <Button
              className="button-outline"
              disabled={write.isPending}
              onClick={() => setAction('delete')}
            >
              Delete draft
            </Button>
          )}
        </div>
      )}
      {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
      {action && (
        <ConfirmationDialog
          title={`${lifecycleLabels[action][0]}?`}
          description={lifecycleLabels[action][1]}
          confirmLabel={lifecycleLabels[action][0]}
          formatFailure={membershipError}
          dismiss={() => setAction(undefined)}
          action={async () => {
            await write.mutateAsync(action);
            setFeedback(lifecycleLabels[action][2]);
            if (action === 'delete') onDelete?.();
          }}
        />
      )}
    </>
  );
}
