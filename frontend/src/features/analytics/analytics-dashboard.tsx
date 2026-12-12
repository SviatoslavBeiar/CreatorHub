import type { ReactNode } from 'react';

import { formatMoney } from '@/features/membership/money';
import type { AnalyticsCurrency, AnalyticsOverview } from './analytics-api';
import { BreakdownChart, TrendChart } from './analytics-charts';
import { formatInstant } from './analytics-format';

const count = (value: number | bigint) => value.toLocaleString();
const unavailable = 'Unavailable';

function money(amount: string | null, currency: AnalyticsCurrency) {
  return amount === null
    ? unavailable
    : formatMoney({ amountMinor: amount, currency });
}

function Metrics({
  items,
  emphasis = false,
}: {
  items: [string, ReactNode][];
  emphasis?: boolean;
}) {
  return (
    <dl
      className={
        emphasis
          ? 'analytics-metrics analytics-metrics-primary'
          : 'analytics-metrics'
      }
    >
      {items.map(([label, value]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}

function Revenue({ data }: { data: AnalyticsOverview }) {
  const { revenue, financialHistoryStatus } = data;
  const canReport = financialHistoryStatus !== 'UNAVAILABLE';
  return (
    <section className="analytics-section" aria-labelledby="analytics-revenue">
      <header className="analytics-section-heading">
        <h2 id="analytics-revenue">Revenue</h2>
        <p className="muted">
          Verified collections before refunds, disputes and other adjustments.
        </p>
      </header>
      {financialHistoryStatus === 'PARTIAL' && (
        <p className="notice">
          Some financial records lack verified ordinary payment evidence. Only
          confirmed collections appear here.
        </p>
      )}
      {!canReport && (
        <p className="notice">
          Financial history is unavailable for the configured billing
          environment.
        </p>
      )}
      {revenue.length === 0 && canReport && (
        <p className="surface">
          No verified collections in the selected range.
        </p>
      )}
      {revenue.map((group) => {
        const format = (value: bigint) => money(String(value), group.currency);
        const dates = group.series.map((point) => point.date);
        return (
          <section
            className="surface analytics-currency-report"
            key={group.currency}
            aria-label={`${group.currency} revenue`}
          >
            <h3>{group.currency} revenue</h3>
            <Metrics
              emphasis
              items={[
                [
                  'Gross collections',
                  canReport
                    ? money(group.grossMinor, group.currency)
                    : unavailable,
                ],
                [
                  'Platform application fees',
                  canReport
                    ? money(group.platformFeesMinor, group.currency)
                    : unavailable,
                ],
                [
                  'Collections after platform fees',
                  canReport
                    ? money(group.afterPlatformFeesMinor, group.currency)
                    : unavailable,
                ],
              ]}
            />
            <dl className="analytics-payment-counts">
              <div>
                <dt>Successful payments</dt>
                <dd>{canReport ? count(group.payments) : unavailable}</dd>
              </div>
              <div>
                <dt>Renewal payments</dt>
                <dd>{canReport ? count(group.renewals) : unavailable}</dd>
              </div>
            </dl>
            {canReport && group.platformFeesMinor === null && (
              <p className="muted">
                Some payments lack a recorded platform fee in the charge
                currency. Processing fees and payouts are outside this report.
              </p>
            )}
            {canReport && (
              <div className="analytics-chart-grid">
                <TrendChart
                  title={`Revenue trend (${group.currency})`}
                  dates={dates}
                  values={group.series.map((point) => BigInt(point.grossMinor))}
                  format={format}
                />
                <TrendChart
                  title={`New paid members (${group.currency})`}
                  dates={dates}
                  values={group.series.map((point) =>
                    BigInt(point.newPaidMembers),
                  )}
                  format={count}
                />
              </div>
            )}
            <h4 className="analytics-snapshot-title">
              Recurring revenue snapshot
            </h4>
            <Metrics
              items={[
                [
                  'Monthly recurring revenue (MRR)',
                  money(group.recurring.mrrMinor, group.currency),
                ],
                [
                  'Annual recurring revenue (ARR)',
                  money(group.recurring.arrMinor, group.currency),
                ],
                [
                  'Monthly revenue per paid member (ARPU)',
                  money(group.recurring.arpuMinor, group.currency),
                ],
                [
                  'Qualifying members',
                  data.members.snapshotStatus === 'UNAVAILABLE'
                    ? unavailable
                    : count(group.recurring.activeMembers),
                ],
              ]}
            />
            <p className="muted">
              Contractual value of qualifying memberships at the time of this
              report. Annual prices are normalized over twelve months.
            </p>
          </section>
        );
      })}
    </section>
  );
}

function Audience({ data }: { data: AnalyticsOverview }) {
  const { members, audience } = data;
  const current = (value: number) =>
    members.snapshotStatus === 'UNAVAILABLE' ? unavailable : count(value);
  const history = (value: number) =>
    data.financialHistoryStatus === 'UNAVAILABLE' ? unavailable : count(value);
  return (
    <section
      className="surface analytics-section"
      aria-labelledby="analytics-audience"
    >
      <header className="analytics-section-heading">
        <h2 id="analytics-audience">Members and audience</h2>
        <p className="muted">
          Current snapshots use qualifying paid access. Joining and ending
          counts use the selected period.
        </p>
      </header>
      {members.snapshotStatus === 'PARTIAL' && (
        <p className="notice">
          Some billing observations are stale or incomplete. Current membership
          counts include only verified access. Recurring totals may be
          unavailable.
        </p>
      )}
      {members.snapshotStatus === 'UNAVAILABLE' && (
        <p className="notice">Current paid membership data is unavailable.</p>
      )}
      {members.oldestLifecycleObservationAt && (
        <p className="muted">
          Oldest relevant billing observation{' '}
          <time dateTime={members.oldestLifecycleObservationAt}>
            {formatInstant(
              members.oldestLifecycleObservationAt,
              data.range.timezone,
            )}
          </time>
        </p>
      )}
      <Metrics
        items={[
          ['Active paid members', current(members.active)],
          ['Scheduled cancellations', current(members.scheduledCancellations)],
          ['Expired access', current(members.expiredAccess)],
          [
            'Memberships with payment problems',
            current(members.paymentProblems),
          ],
          ['New paid members', history(members.newPaidMembers)],
          ['Effective memberships ended', history(members.endedMemberships)],
          ['Followers', count(audience.followers)],
          ['New follows still active', count(audience.newSurvivingFollows)],
          ['Paid members also following', current(audience.paidFollowers)],
          ['Unique current audience', current(audience.uniqueCurrentAudience)],
          [
            'Churn',
            members.churnPercent === null
              ? unavailable
              : `${members.churnPercent}%`,
          ],
        ]}
      />
      <p className="muted">
        Current follow relationships support surviving counts. Churn, retention
        and historical net follower growth need more history than is available.
      </p>
      <BreakdownChart
        title="Monthly and annual memberships"
        entries={[
          { key: 'monthly', label: 'Monthly', value: members.monthly },
          { key: 'yearly', label: 'Annual', value: members.yearly },
        ]}
        empty={
          members.snapshotStatus === 'CURRENT'
            ? 'No qualifying paid members.'
            : 'No qualifying data to chart.'
        }
      />
    </section>
  );
}

function Tiers({ data }: { data: AnalyticsOverview }) {
  return (
    <section
      className="surface analytics-section"
      aria-labelledby="analytics-tiers"
    >
      <h2 id="analytics-tiers">Membership tiers</h2>
      {data.tiersTruncated && (
        <p className="muted">
          The tier report is limited to 200 rows. Creator-wide totals cover all
          tiers.
        </p>
      )}
      {data.tiers.length === 0 ? (
        <p className="muted">No membership tiers yet.</p>
      ) : (
        <>
          <BreakdownChart
            title="Membership tier distribution"
            entries={data.tiers.map((tier) => ({
              key: tier.id,
              label: tier.name,
              value: tier.activeMembers,
            }))}
            empty="No qualifying tier members to chart."
          />
          <div
            className="analytics-table-wrap"
            tabIndex={0}
            role="region"
            aria-label="Membership tier summary"
          >
            <table className="analytics-table">
              <thead>
                <tr>
                  <th scope="col">Tier</th>
                  <th scope="col">Active members</th>
                  <th scope="col">Monthly / annual</th>
                  <th scope="col">Collected</th>
                  <th scope="col">MRR</th>
                </tr>
              </thead>
              <tbody>
                {data.tiers.map((tier) => (
                  <tr key={tier.id}>
                    <th scope="row">
                      {tier.name}
                      <small className="muted">{label(tier.status)}</small>
                    </th>
                    <td>
                      {data.members.snapshotStatus === 'UNAVAILABLE'
                        ? unavailable
                        : count(tier.activeMembers)}
                    </td>
                    <td>
                      {data.members.snapshotStatus === 'UNAVAILABLE'
                        ? unavailable
                        : `${count(tier.monthlyMembers)} / ${count(tier.yearlyMembers)}`}
                    </td>
                    <td>
                      {data.financialHistoryStatus === 'UNAVAILABLE'
                        ? unavailable
                        : tier.revenue.length
                          ? tier.revenue.map((row) => (
                              <div key={row.currency}>
                                {money(row.grossMinor, row.currency)}
                              </div>
                            ))
                          : 'No collections'}
                    </td>
                    <td>
                      {tier.revenue.length
                        ? tier.revenue.map((row) => (
                            <div key={row.currency}>
                              {money(row.mrrMinor, row.currency)}
                            </div>
                          ))
                        : '—'}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
    </section>
  );
}

function Content({ data }: { data: AnalyticsOverview }) {
  const { content } = data;
  return (
    <section
      className="surface analytics-section"
      aria-labelledby="analytics-content"
    >
      <header className="analytics-section-heading">
        <h2 id="analytics-content">Content engagement</h2>
        <p className="muted">
          Only likes and visible discussion that still exist are included.
          Legacy likes without a date appear separately.
        </p>
      </header>
      <Metrics
        items={[
          ['Published posts now', count(content.publishedPosts)],
          ['Draft posts now', count(content.draftPosts)],
          ['Likes in period', count(content.likes)],
          ['Older likes without a date', count(content.undatedLikes)],
          ['Visible comments', count(content.comments)],
          ['Visible replies', count(content.replies)],
        ]}
      />
      <BreakdownChart
        title="Top posts"
        entries={content.topPosts.map((post) => ({
          key: post.id,
          label: post.title,
          value: post.likes + post.comments + post.replies,
        }))}
        empty="No qualifying engagement in this period."
      />
      {content.topPosts.length > 0 && (
        <div
          className="analytics-table-wrap"
          tabIndex={0}
          role="region"
          aria-label="Top post details"
        >
          <table className="analytics-table">
            <thead>
              <tr>
                <th scope="col">Post</th>
                <th scope="col">Likes</th>
                <th scope="col">Undated likes</th>
                <th scope="col">Comments</th>
                <th scope="col">Replies</th>
              </tr>
            </thead>
            <tbody>
              {content.topPosts.map((post) => (
                <tr key={post.id}>
                  <th scope="row">
                    {post.title}
                    <small className="muted">{label(post.status)}</small>
                  </th>
                  <td>{count(post.likes)}</td>
                  <td>{count(post.undatedLikes)}</td>
                  <td>{count(post.comments)}</td>
                  <td>{count(post.replies)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

function label(value: string) {
  const words = value.toLowerCase().replaceAll('_', ' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

export function AnalyticsDashboard({ data }: { data: AnalyticsOverview }) {
  return (
    <>
      <Revenue data={data} />
      <Audience data={data} />
      <Tiers data={data} />
      <Content data={data} />
      <section
        className="surface analytics-section"
        aria-labelledby="analytics-activity"
      >
        <h2 id="analytics-activity">Recent activity</h2>
        {data.activity.length === 0 ? (
          <p className="muted">No activity in this period.</p>
        ) : (
          <ul className="analytics-activity">
            {data.activity.map((item, index) => (
              <li key={`${item.occurredAt}:${item.kind}:${index}`}>
                <div>
                  <strong>{label(item.kind)}</strong>
                  {item.label && <span>{item.label}</span>}
                </div>
                <time dateTime={item.occurredAt}>
                  {formatInstant(item.occurredAt, data.range.timezone)}
                </time>
              </li>
            ))}
          </ul>
        )}
      </section>
    </>
  );
}
