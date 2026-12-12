import { useId, useRef, useState } from 'react';

import { Button } from '@/components/button';
import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  currencies,
  isCurrency,
  offer,
  retire,
  type BillingInterval,
  type Currency,
  type OfferInput,
  type Price,
  type PriceHistory,
  type Tier,
} from './membership-api';
import { membershipError } from './membership-errors';
import { useMembershipWrite } from './membership-queries';
import { amountInput, formatMoney, parseMinorAmount } from './money';

type Feedback = { message: string; error?: boolean };
type Write =
  | { type: 'offer'; interval: BillingInterval; input: OfferInput }
  | { type: 'retire'; price: Price };

function IntervalOffer({
  interval,
  current,
  currency,
  maximum,
  busy,
  lastPublishedOffer,
  onWrite,
  onFeedback,
}: {
  interval: BillingInterval;
  current: Price | null;
  currency: Currency | '';
  maximum: number;
  busy: boolean;
  lastPublishedOffer: boolean;
  onWrite: (action: Write) => Promise<PriceHistory>;
  onFeedback: (feedback?: Feedback) => void;
}) {
  const [amount, setAmount] = useState(
    current ? amountInput(current.amountMinor) : '',
  );
  const [confirm, setConfirm] = useState(false);
  const [invalid, setInvalid] = useState(false);
  const submitting = useRef(false);
  const id = useId();
  const name = interval === 'MONTHLY' ? 'monthly' : 'annual';
  const label = interval === 'MONTHLY' ? 'Monthly price' : 'Annual price';

  async function submit() {
    if (busy || submitting.current) return;
    onFeedback();
    if (!currency) {
      onFeedback({
        message: 'Select a currency before setting a price.',
        error: true,
      });
      return;
    }
    const minor = parseMinorAmount(amount, maximum);
    if (minor === undefined) {
      setInvalid(true);
      onFeedback({
        message: `Enter a price from ${formatMoney({ amountMinor: 1, currency })} to ${formatMoney({ amountMinor: maximum, currency })}, with up to two decimal places.`,
        error: true,
      });
      return;
    }
    setInvalid(false);
    submitting.current = true;
    try {
      await onWrite({
        type: 'offer',
        interval,
        input: {
          amountMinor: minor,
          currency,
          expectedCurrentPriceId: current?.id ?? null,
        },
      });
      onFeedback({
        message:
          current?.amountMinor === minor
            ? 'The current price is unchanged.'
            : `${label} saved.`,
      });
    } catch (failure) {
      onFeedback({ message: membershipError(failure), error: true });
    } finally {
      submitting.current = false;
    }
  }

  return (
    <div className="membership-offer">
      <form
        className="profile-form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <label className="staff-field">
          <span>{label}</span>
          <input
            inputMode="decimal"
            maxLength={11}
            value={amount}
            aria-invalid={invalid}
            aria-describedby={id}
            disabled={busy}
            onChange={(event) => {
              setAmount(event.target.value);
              setInvalid(false);
            }}
          />
        </label>
        <p id={id} className="muted">
          {interval === 'MONTHLY'
            ? 'Amount for one month.'
            : 'Amount for one full year.'}
        </p>
        {current && (
          <p>
            Current offer <strong>{formatMoney(current)}</strong>
          </p>
        )}
        <div className="button-row">
          <Button className="button-primary" type="submit" disabled={busy}>
            Set {name} price
          </Button>
          {current && (
            <Button
              className="button-outline"
              disabled={busy || lastPublishedOffer}
              onClick={() => setConfirm(true)}
            >
              Retire {name} price
            </Button>
          )}
        </div>
        {lastPublishedOffer && (
          <p className="muted">
            Withdraw this tier before retiring its final current offer.
          </p>
        )}
      </form>
      {confirm && current && (
        <ConfirmationDialog
          title={`Retire ${name} price?`}
          description="This removes the offer from the tier. Its amount and dates will stay in price history."
          confirmLabel={`Retire ${name} price`}
          dismiss={() => setConfirm(false)}
          formatFailure={membershipError}
          action={async () => {
            await onWrite({ type: 'retire', price: current });
            onFeedback({ message: `${label} retired.` });
          }}
        />
      )}
    </div>
  );
}

const date = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});

export function TierPrices({
  history,
  tier,
}: {
  history: PriceHistory;
  tier: Tier;
}) {
  const currencyHintId = useId();
  const [chosenCurrency, setChosenCurrency] = useState<Currency | ''>('');
  const [feedback, setFeedback] = useState<Feedback>();
  const currency = history.currency ?? chosenCurrency;
  const write = useMembershipWrite((token, action: Write) =>
    action.type === 'offer'
      ? offer(token, tier.id, action.interval, action.input)
      : retire(token, tier.id, action.price),
  );
  const monthly =
    history.prices.find(
      (row) => row.retiredAt === null && row.billingInterval === 'MONTHLY',
    ) ?? null;
  const yearly =
    history.prices.find(
      (row) => row.retiredAt === null && row.billingInterval === 'YEARLY',
    ) ?? null;
  return (
    <>
      {tier.status !== 'ARCHIVED' && (
        <section className="surface" aria-label="Current prices">
          <h2>Current offers</h2>
          <p className="muted">
            Changing an amount creates a new price version and keeps the
            previous offer in history.
          </p>
          {history.currency ? (
            <p>
              Membership currency <strong>{history.currency}</strong>
            </p>
          ) : (
            <div className="staff-field justify-self-start">
              <label className="staff-field">
                <span>Currency</span>
                <select
                  value={chosenCurrency}
                  disabled={write.isPending}
                  aria-describedby={currencyHintId}
                  onChange={(event) => {
                    if (
                      isCurrency(event.target.value) ||
                      event.target.value === ''
                    ) {
                      setChosenCurrency(event.target.value);
                    }
                  }}
                >
                  <option value="">Select a currency</option>
                  {currencies.map((code) => (
                    <option key={code} value={code}>
                      {code}
                    </option>
                  ))}
                </select>
              </label>
              <p id={currencyHintId} className="field-hint">
                The first price locks the currency across all your tiers.
              </p>
            </div>
          )}
          <div className="membership-cards">
            {(
              [
                { interval: 'MONTHLY', price: monthly, other: yearly },
                { interval: 'YEARLY', price: yearly, other: monthly },
              ] as const
            ).map(({ interval, price, other }) => (
              <IntervalOffer
                key={`${interval}:${price?.id ?? 'new'}`}
                interval={interval}
                current={price}
                currency={currency}
                maximum={history.maxAmountMinor}
                busy={write.isPending}
                lastPublishedOffer={
                  tier.status === 'PUBLISHED' && Boolean(price && !other)
                }
                onWrite={write.mutateAsync}
                onFeedback={setFeedback}
              />
            ))}
          </div>
          {feedback && (
            <FeedbackMessage error={feedback.error}>
              {feedback.message}
            </FeedbackMessage>
          )}
        </section>
      )}
      <section className="surface" aria-label="Price history">
        <h2>Price history</h2>
        {history.prices.length > 0 ? (
          <div
            className="staff-table-scroll"
            tabIndex={0}
            role="region"
            aria-label="Price versions"
          >
            <table className="staff-table">
              <thead>
                <tr>
                  <th scope="col">Billing interval</th>
                  <th scope="col">Amount</th>
                  <th scope="col">Version</th>
                  <th scope="col">Status</th>
                  <th scope="col">Created</th>
                  <th scope="col">Retired</th>
                </tr>
              </thead>
              <tbody>
                {history.prices.map((row) => (
                  <tr key={row.id}>
                    <td>
                      {row.billingInterval === 'MONTHLY' ? 'Monthly' : 'Annual'}
                    </td>
                    <td>{formatMoney(row)}</td>
                    <td>{row.versionNumber}</td>
                    <td>
                      <span
                        className={
                          row.retiredAt ? 'badge badge-neutral' : 'badge'
                        }
                      >
                        {row.retiredAt ? 'Retired' : 'Current'}
                      </span>
                    </td>
                    <td>
                      <time dateTime={row.createdAt}>
                        {date.format(new Date(row.createdAt))}
                      </time>
                    </td>
                    <td>
                      {row.retiredAt ? (
                        <time dateTime={row.retiredAt}>
                          {date.format(new Date(row.retiredAt))}
                        </time>
                      ) : (
                        '—'
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p className="muted">No prices have been set for this tier.</p>
        )}
      </section>
    </>
  );
}
