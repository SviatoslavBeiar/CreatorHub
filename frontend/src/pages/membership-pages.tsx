import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  reorder,
  type Tier,
  type Workspace,
} from '@/features/membership/membership-api';
import { membershipError } from '@/features/membership/membership-errors';
import {
  useMembershipPrices,
  useMembershipTier,
  useMembershipWorkspace,
  useMembershipWrite,
} from '@/features/membership/membership-queries';
import {
  MembershipCards,
  TierActions,
  TierReadiness,
  TierStatusBadge,
} from '@/features/membership/membership-ui';
import { formatMoney } from '@/features/membership/money';
import { TierEditor } from '@/features/membership/tier-editor';
import { TierPrices } from '@/features/membership/tier-prices';
import { ProfileQueryData } from '@/features/profile/profile-ui';

const root = '/studio/memberships';

function TierLinks({ tier }: { tier: Tier }) {
  return (
    <div className="button-row">
      {tier.status !== 'ARCHIVED' && (
        <Link className="button button-outline" to={`${root}/${tier.id}`}>
          Edit tier
        </Link>
      )}
      <Link className="button button-outline" to={`${root}/${tier.id}/prices`}>
        {tier.status === 'ARCHIVED' ? 'View price history' : 'Manage prices'}
      </Link>
      <Link className="button button-outline" to={`${root}/${tier.id}/preview`}>
        Preview tier
      </Link>
    </div>
  );
}

function TierSummary({ tier }: { tier: Tier }) {
  return (
    <>
      <div className="staff-list-heading">
        <h2>{tier.name}</h2>
        <TierStatusBadge status={tier.status} />
      </div>
      {tier.description && (
        <p className="membership-description">{tier.description}</p>
      )}
      <div className="membership-summary muted">
        {tier.monthlyPrice && (
          <span>{formatMoney(tier.monthlyPrice)} per month</span>
        )}
        {tier.yearlyPrice && (
          <span>{formatMoney(tier.yearlyPrice)} per year</span>
        )}
        {!tier.monthlyPrice && !tier.yearlyPrice && (
          <span>No current offers</span>
        )}
        <span>
          {tier.benefits.length}{' '}
          {tier.benefits.length === 1 ? 'benefit' : 'benefits'}
        </span>
      </div>
    </>
  );
}

function TierDirectory({ workspace }: { workspace: Workspace }) {
  const active = workspace.tiers.filter((tier) => tier.status !== 'ARCHIVED');
  const write = useMembershipWrite(reorder);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');

  async function move(index: number, offset: number) {
    if (write.isPending) return;
    const ids = active.map(({ id }) => id);
    const other = index + offset;
    const source = ids[index];
    const target = ids[other];
    if (!source || !target) return;
    ids[index] = target;
    ids[other] = source;
    setNotice('');
    setError('');
    try {
      await write.mutateAsync(ids);
      setNotice('Tier order updated.');
    } catch (failure) {
      setError(membershipError(failure));
    }
  }

  return (
    <>
      <section className="surface" aria-label="Membership currency">
        <div className="staff-list-heading">
          <h2>Membership currency</h2>
          {workspace.currency && (
            <span className="badge">{workspace.currency}</span>
          )}
        </div>
        <p className="muted">
          {workspace.currency
            ? 'All your tiers use this currency.'
            : 'Select a currency when you set your first price. It will apply to all your tiers.'}
        </p>
        <p className="muted">{active.length} of 10 active tiers</p>
      </section>
      {notice && <FeedbackMessage>{notice}</FeedbackMessage>}
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      {workspace.tiers.length === 0 && (
        <section className="surface">
          <h2>No membership tiers yet</h2>
          <p>
            Start with a draft, then set prices and preview it before
            publication.
          </p>
        </section>
      )}
      {workspace.tiers.map((tier, index) => (
        <section
          className="surface membership-tier-row"
          data-studio-status={tier.status}
          key={tier.id}
          aria-label={tier.name}
        >
          <TierSummary tier={tier} />
          <TierLinks tier={tier} />
          <TierActions tier={tier} />
          {tier.status !== 'ARCHIVED' && active.length > 1 && (
            <div className="button-row" aria-label="Tier order">
              <Button
                className="button-outline"
                aria-label={`Move ${tier.name} up`}
                disabled={index === 0 || write.isPending}
                onClick={() => void move(index, -1)}
              >
                Move up
              </Button>
              <Button
                className="button-outline"
                aria-label={`Move ${tier.name} down`}
                disabled={index === active.length - 1 || write.isPending}
                onClick={() => void move(index, 1)}
              >
                Move down
              </Button>
            </div>
          )}
        </section>
      ))}
    </>
  );
}

export function MembershipsPage() {
  const query = useMembershipWorkspace();
  return (
    <>
      <header className="page-heading page-actions">
        <div>
          <h1>Memberships</h1>
          <p>
            Manage the tiers and prices shown on your creator page. Membership
            purchases are not available yet.
          </p>
        </div>
        <Link className="button button-primary" to={`${root}/new`}>
          Create tier
        </Link>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading membership tiers…"
        formatFailure={membershipError}
      >
        {(workspace) => <TierDirectory workspace={workspace} />}
      </ProfileQueryData>
    </>
  );
}

export function NewMembershipPage() {
  return (
    <>
      <Link className="text-link justify-self-start" to={root}>
        Back to memberships
      </Link>
      <header className="page-heading">
        <h1>Create membership tier</h1>
        <p>
          Start with a private draft. Set prices after you save its details.
        </p>
      </header>
      <TierEditor />
    </>
  );
}

function EditTier({ tier }: { tier: Tier }) {
  const navigate = useNavigate();
  const history = useMembershipPrices(tier.id);
  const deletable =
    tier.status === 'DRAFT' &&
    tier.firstPublishedAt === null &&
    history.isSuccess &&
    history.data.prices.length === 0;
  return (
    <>
      <section className="surface">
        <TierSummary tier={tier} />
        <div className="button-row">
          <Link
            className="button button-outline"
            to={`${root}/${tier.id}/prices`}
          >
            Manage prices
          </Link>
          <Link
            className="button button-outline"
            to={`${root}/${tier.id}/preview`}
          >
            Preview tier
          </Link>
        </div>
        <TierActions
          tier={tier}
          deletable={deletable}
          onDelete={() => void navigate(root)}
        />
      </section>
      <TierReadiness tier={tier} />
      {tier.status !== 'ARCHIVED' && <TierEditor key={tier.id} tier={tier} />}
    </>
  );
}

export function EditMembershipPage() {
  const { tierId = '' } = useParams();
  const query = useMembershipTier(tierId);
  return (
    <>
      <Link className="text-link justify-self-start" to={root}>
        Back to memberships
      </Link>
      <header className="page-heading">
        <h1>Membership tier</h1>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading membership tier…"
        formatFailure={membershipError}
      >
        {(tier) => <EditTier key={tier.id} tier={tier} />}
      </ProfileQueryData>
    </>
  );
}

export function MembershipPricesPage() {
  const { tierId = '' } = useParams();
  const query = useMembershipTier(tierId);
  const history = useMembershipPrices(tierId);
  return (
    <>
      <Link className="text-link justify-self-start" to={root}>
        Back to memberships
      </Link>
      <header className="page-heading">
        <h1>Membership prices</h1>
        <p>Review current offers and retained price versions.</p>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading membership tier…"
        formatFailure={membershipError}
      >
        {(tier) => (
          <>
            <section className="surface">
              <TierSummary tier={tier} />
              <Link
                className="text-link justify-self-start"
                to={`${root}/${tier.id}`}
              >
                Back to tier details
              </Link>
            </section>
            <ProfileQueryData
              query={history}
              loading="Loading membership prices…"
              formatFailure={membershipError}
            >
              {(prices) => (
                <TierPrices key={tier.id} history={prices} tier={tier} />
              )}
            </ProfileQueryData>
          </>
        )}
      </ProfileQueryData>
    </>
  );
}

export function MembershipPreviewPage() {
  const { tierId = '' } = useParams();
  const query = useMembershipTier(tierId);
  return (
    <>
      <Link className="text-link justify-self-start" to={root}>
        Back to memberships
      </Link>
      <header className="page-heading">
        <h1>Membership tier preview</h1>
        <p>
          This private preview shows how your saved tier would look on your
          public creator page.
        </p>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading membership preview…"
        formatFailure={membershipError}
      >
        {(tier) => (
          <>
            <section
              className="surface"
              aria-label="Private membership preview"
            >
              <div className="staff-list-heading">
                <h2>Public card preview</h2>
                <TierStatusBadge status={tier.status} />
              </div>
              <MembershipCards key={tier.id} tiers={[tier]} />
            </section>
            <TierReadiness tier={tier} />
            <section className="surface" aria-label="Preview actions">
              <TierLinks tier={tier} />
              <TierActions tier={tier} />
            </section>
          </>
        )}
      </ProfileQueryData>
    </>
  );
}
