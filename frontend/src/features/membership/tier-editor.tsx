import { useId, useRef, useState } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { UnsavedProfileWarning } from '@/components/unsaved-profile-warning';
import { save, type Tier, type TierInput } from './membership-api';
import { membershipError } from './membership-errors';
import { useMembershipWrite } from './membership-queries';

type Benefit = { id: string; text: string };
const empty: TierInput = { name: '', description: '', benefits: [] };
const codePoints = (text: string) => [...text].length;

function propsFromTier(tier: Tier | undefined): TierInput {
  return tier
    ? {
        name: tier.name,
        description: tier.description,
        benefits: tier.benefits,
      }
    : empty;
}

function rows(text: string[]): Benefit[] {
  return text.map((value, index) => ({ id: String(index), text: value }));
}

export function TierEditor({ tier }: { tier?: Tier }) {
  const [saved, setSaved] = useState(() => propsFromTier(tier));
  const [name, setName] = useState(saved.name);
  const [description, setDescription] = useState(saved.description);
  const [benefits, setBenefits] = useState(() => rows(saved.benefits));
  const [created, setCreated] = useState<Tier>();
  const [feedback, setFeedback] = useState('');
  const [error, setError] = useState('');
  const submitting = useRef(false);
  const nextRow = useRef(benefits.length);
  const id = useId();
  const dirty =
    name !== saved.name ||
    description !== saved.description ||
    JSON.stringify(benefits.map((benefit) => benefit.text)) !==
      JSON.stringify(saved.benefits);
  const write = useMembershipWrite((token, input: TierInput) =>
    save(token, tier?.id, input),
  );

  function move(index: number, offset: number) {
    setBenefits((current) => {
      const result = [...current];
      const other = index + offset;
      const source = result[index];
      const target = result[other];
      if (!source || !target) return current;
      result[index] = target;
      result[other] = source;
      return result;
    });
  }

  async function submit() {
    if (!dirty || submitting.current || created) return;
    setError('');
    setFeedback('');
    const input = {
      name: name.trim(),
      description: description.trim(),
      benefits: benefits.map((item) => item.text.trim()),
    };
    if (!input.name || codePoints(input.name) > 80) {
      setError('Enter a tier name between 1 and 80 characters.');
      return;
    }
    if (codePoints(input.description) > 300) {
      setError('Use at most 300 characters in the description.');
      return;
    }
    if (
      input.benefits.some((benefit) => !benefit || codePoints(benefit) > 200)
    ) {
      setError(
        'Enter 1 to 200 characters for each benefit, or remove empty benefits.',
      );
      return;
    }
    submitting.current = true;
    try {
      const result = await write.mutateAsync(input);
      const updated = propsFromTier(result);
      setSaved(updated);
      setName(updated.name);
      setDescription(updated.description);
      setBenefits(rows(updated.benefits));
      nextRow.current = updated.benefits.length;
      if (tier) setFeedback('Membership tier saved.');
      else setCreated(result);
    } catch (failure) {
      setError(membershipError(failure));
    } finally {
      submitting.current = false;
    }
  }

  if (created)
    return (
      <section className="surface" aria-label="Draft created">
        <FeedbackMessage>Membership draft created.</FeedbackMessage>
        <p>Add a monthly or annual offer before publishing {created.name}.</p>
        <div className="button-row">
          <Link
            className="button button-primary"
            to={`/studio/memberships/${created.id}/prices`}
          >
            Manage prices
          </Link>
          <Link
            className="button button-outline"
            to={`/studio/memberships/${created.id}`}
          >
            Edit tier
          </Link>
        </div>
      </section>
    );

  return (
    <section className="surface" aria-label="Tier details">
      <h2>Tier details</h2>
      <form
        className="profile-form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <fieldset className="profile-form" disabled={write.isPending}>
          <label className="staff-field">
            <span>Tier name</span>
            <input
              maxLength={160}
              value={name}
              onChange={(event) => setName(event.target.value)}
            />
          </label>
          <label className="staff-field">
            <span>Description</span>
            <textarea
              maxLength={600}
              rows={4}
              value={description}
              onChange={(event) => setDescription(event.target.value)}
              aria-describedby={`${id}-description`}
            />
          </label>
          <p id={`${id}-description`} className="field-hint muted">
            {codePoints(description)}/300 characters. Add a description before
            publishing.
          </p>
          <fieldset className="profile-link-editor">
            <legend>Benefits</legend>
            <p className="muted">
              List up to 10 benefits in the order they should appear.
            </p>
            {benefits.map((benefit, index) => (
              <div className="membership-benefit-row" key={benefit.id}>
                <label className="staff-field">
                  <span>Benefit {index + 1}</span>
                  <input
                    value={benefit.text}
                    maxLength={400}
                    onChange={(event) => {
                      const text = event.target.value;
                      setBenefits((current) =>
                        current.map((item) =>
                          item.id === benefit.id ? { ...item, text } : item,
                        ),
                      );
                    }}
                  />
                </label>
                <div className="button-row">
                  <Button
                    className="button-outline"
                    aria-label={`Move benefit ${index + 1} up`}
                    disabled={index === 0}
                    onClick={() => move(index, -1)}
                  >
                    Move up
                  </Button>
                  <Button
                    className="button-outline"
                    aria-label={`Move benefit ${index + 1} down`}
                    disabled={index === benefits.length - 1}
                    onClick={() => move(index, 1)}
                  >
                    Move down
                  </Button>
                  <Button
                    className="button-outline"
                    aria-label={`Remove benefit ${index + 1}`}
                    onClick={() =>
                      setBenefits((current) =>
                        current.filter((item) => item.id !== benefit.id),
                      )
                    }
                  >
                    Remove
                  </Button>
                </div>
              </div>
            ))}
            <Button
              className="button-outline justify-self-start"
              disabled={benefits.length === 10}
              onClick={() => {
                const rowId = String(nextRow.current++);
                setBenefits((current) => [...current, { id: rowId, text: '' }]);
              }}
            >
              Add benefit
            </Button>
          </fieldset>
          <Button
            className="button-primary justify-self-start"
            type="submit"
            disabled={!dirty}
          >
            {write.isPending
              ? 'Saving tier…'
              : tier
                ? 'Save tier'
                : 'Create draft'}
          </Button>
        </fieldset>
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
        {feedback && <FeedbackMessage>{feedback}</FeedbackMessage>}
      </form>
      <UnsavedProfileWarning dirty={dirty} context="tier" />
    </section>
  );
}
