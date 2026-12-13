import { useMutation } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { PublicLayout } from '@/components/public-layout';
import { useAuth } from '@/features/auth/auth-context';
import {
  onboard,
  type Category,
  type Onboarding,
} from '@/features/creator/creator-api';
import { creatorErrorMessage } from '@/features/creator/creator-errors';
import {
  useCreatorCategories,
  useCreatorEligibility,
} from '@/features/creator/creator-queries';
import {
  CategoryPicker,
  CreatorAboutField,
  CreatorIdentityFields,
} from '@/features/creator/creator-ui';
import {
  emptyCreatorDraft,
  normalizeSlug,
  validateDetails,
  validateIdentity,
  type CreatorDraft,
} from '@/features/creator/creator-validation';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import { ApiError } from '@/shared/api/problem-details';
import './creator-studio.css';

export function BecomeCreatorPage() {
  const { state, store } = useAuth();
  const eligible = useCreatorEligibility();
  return (
    <PublicLayout>
      <div className="container profile-public-area studio-onboarding">
        <div className="page-stack profile-page">
          <section className="surface creator-intro">
            <header className="page-heading">
              <h1>Become a creator</h1>
              <p>Give your creative work a home on CreatorHub.</p>
            </header>
            <p>
              Create a page with its own name, public address, images and links.
              Start in private, then publish when it’s ready for people to
              discover and follow.
            </p>
            {state.status === 'guest' && (
              <div className="button-row">
                <Link className="button button-primary" to="/login">
                  Sign in to get started
                </Link>
                <Link className="button button-outline" to="/register">
                  Create an account
                </Link>
              </div>
            )}
            {state.status === 'loading' && (
              <FeedbackMessage>Checking sign-in status…</FeedbackMessage>
            )}
            {state.status === 'unavailable' && (
              <div className="button-row">
                <FeedbackMessage error>
                  Could not check your account.
                </FeedbackMessage>
                <Button className="button-outline" onClick={store.restore}>
                  Try again
                </Button>
              </div>
            )}
            {state.status === 'authenticated' && (
              <ProfileQueryData
                query={eligible}
                loading="Checking your account…"
                formatFailure={creatorErrorMessage}
              >
                {(status) =>
                  status.state === 'COMPLETED' ? (
                    <Link
                      className="button button-primary justify-self-start"
                      to="/studio"
                    >
                      Open Creator Studio
                    </Link>
                  ) : (
                    <Link
                      className="button button-primary justify-self-start"
                      to="/creator/onboarding"
                    >
                      Start onboarding
                    </Link>
                  )
                }
              </ProfileQueryData>
            )}
          </section>
          <section className="surface">
            <h2>Share your work on your own terms</h2>
            <p>
              Choose categories that describe your work. A follow is a free way
              for people to save your page. Memberships and monetization are
              planned for later phases.
            </p>
            <Link
              className="text-link justify-self-start"
              to="/discover/creators"
            >
              Discover creators
            </Link>
          </section>
        </div>
      </div>
    </PublicLayout>
  );
}

const steps = ['Identity', 'Categories and about', 'Review and create'];

function OnboardingWizard({
  categories,
  rulesVersion,
}: {
  categories: Category[];
  rulesVersion: string;
}) {
  const { store } = useAuth();
  const navigate = useNavigate();
  const [step, setStep] = useState(0);
  const [draft, setDraft] = useState(emptyCreatorDraft);
  const [accepted, setAccepted] = useState(false);
  const [error, setError] = useState('');
  const [created, setCreated] = useState(false);
  const [opening, setOpening] = useState(false);
  const submitting = useRef(false);
  const creation = useMutation({
    mutationFn: (payload: Onboarding) =>
      store.authorized((token) => onboard(token, payload)),
  });

  function update(patch: Partial<CreatorDraft>) {
    setDraft((current) => ({ ...current, ...patch }));
    setError('');
  }

  async function openStudio() {
    setOpening(true);
    setError('');
    try {
      const current = await store.reconcile();
      if (!current.roles.includes('CREATOR')) {
        const fresh = await store.reconcile();
        if (!fresh.roles.includes('CREATOR'))
          throw new Error('Creator role has not synchronized.');
      }
      await navigate('/studio', { replace: true });
    } catch {
      setError('Your draft is saved. Try opening Creator Studio again.');
    } finally {
      setOpening(false);
    }
  }

  async function submit() {
    if (submitting.current) return;
    setError('');
    const invalid =
      step === 0
        ? validateIdentity(draft, true)
        : validateDetails(draft, false);
    if (invalid) {
      setError(invalid);
      return;
    }
    if (step < 2) {
      setStep((current) => current + 1);
      return;
    }
    if (!accepted) {
      setError('Accept the creator guidelines to create your page.');
      return;
    }
    submitting.current = true;
    try {
      await creation.mutateAsync({
        slug: normalizeSlug(draft.slug),
        displayName: draft.displayName.trim(),
        tagline: draft.tagline.trim(),
        about: draft.about.trim() || undefined,
        categorySlugs: draft.categorySlugs,
        acceptRules: true,
        rulesVersion,
      });
      setCreated(true);
      await openStudio();
    } catch (failure) {
      if (
        failure instanceof ApiError &&
        failure.problem?.code === 'creator_exists'
      ) {
        setCreated(true);
        await openStudio();
        return;
      }
      if (
        failure instanceof ApiError &&
        failure.problem?.code === 'creator_slug_unavailable'
      )
        setStep(0);
      setError(creatorErrorMessage(failure));
    } finally {
      submitting.current = false;
    }
  }

  if (created)
    return (
      <section className="surface">
        <FeedbackMessage>
          Your creator page is saved as a draft.
        </FeedbackMessage>
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
        <Button
          className="button-primary justify-self-start"
          disabled={opening}
          onClick={() => void openStudio()}
        >
          {opening ? 'Opening Creator Studio…' : 'Open Creator Studio'}
        </Button>
      </section>
    );

  return (
    <>
      <ol className="creator-steps" aria-label="Onboarding progress">
        {steps.map((label, index) => (
          <li key={label} aria-current={index === step ? 'step' : undefined}>
            <span>{index + 1}</span> {label}
          </li>
        ))}
      </ol>
      <section className="surface creator-onboarding-form">
        <form
          className="profile-form"
          noValidate
          onSubmit={(event) => {
            event.preventDefault();
            void submit();
          }}
        >
          <fieldset className="profile-form" disabled={creation.isPending}>
            {step === 0 && (
              <CreatorIdentityFields draft={draft} update={update} />
            )}
            {step === 1 && (
              <>
                <CategoryPicker
                  categories={categories}
                  selected={draft.categorySlugs}
                  update={(categorySlugs) => update({ categorySlugs })}
                />
                <CreatorAboutField
                  value={draft.about}
                  update={(about) => update({ about })}
                />
              </>
            )}
            {step === 2 && (
              <>
                <section className="creator-review">
                  <h2>{draft.displayName.trim()}</h2>
                  <p className="muted">/c/{normalizeSlug(draft.slug)}</p>
                  <p>{draft.tagline.trim()}</p>
                  <p>
                    {categories
                      .filter((category) =>
                        draft.categorySlugs.includes(category.slug),
                      )
                      .map((category) => category.name)
                      .join(' · ')}
                  </p>
                  {draft.about.trim() && (
                    <p className="profile-bio">{draft.about.trim()}</p>
                  )}
                </section>
                <p>
                  Use a name and content you’re entitled to share, describe your
                  work accurately, and respect other people’s privacy. Your page
                  remains a private draft until you publish it.
                </p>
                <label className="creator-checkbox">
                  <input
                    type="checkbox"
                    checked={accepted}
                    onChange={(event) => {
                      setAccepted(event.currentTarget.checked);
                      setError('');
                    }}
                  />
                  I accept the creator guidelines
                </label>
              </>
            )}
            {error && <FeedbackMessage error>{error}</FeedbackMessage>}
            <div className="button-row">
              {step > 0 && (
                <Button
                  className="button-outline"
                  onClick={() => {
                    setError('');
                    setStep((current) => current - 1);
                  }}
                >
                  Back
                </Button>
              )}
              <Button className="button-primary" type="submit">
                {creation.isPending
                  ? 'Creating draft…'
                  : step < 2
                    ? 'Continue'
                    : 'Create creator page'}
              </Button>
            </div>
          </fieldset>
        </form>
      </section>
    </>
  );
}

function EligibleOnboarding({ rulesVersion }: { rulesVersion: string }) {
  const categories = useCreatorCategories();
  return (
    <ProfileQueryData
      query={categories}
      loading="Loading creator categories…"
      formatFailure={creatorErrorMessage}
    >
      {(items) => (
        <OnboardingWizard categories={items} rulesVersion={rulesVersion} />
      )}
    </ProfileQueryData>
  );
}

export function CreatorOnboardingPage() {
  const eligible = useCreatorEligibility();
  return (
    <div className="page-stack profile-page studio-onboarding">
      <header className="page-heading">
        <h1>Set up your creator page</h1>
        <p>Choose your creator identity and save your first draft.</p>
      </header>
      <ProfileQueryData
        query={eligible}
        loading="Checking your eligibility…"
        formatFailure={creatorErrorMessage}
      >
        {(status) =>
          status.state === 'ELIGIBLE' ? (
            <EligibleOnboarding rulesVersion={status.rulesVersion} />
          ) : (
            <section className="surface">
              <h2>Your creator page already exists</h2>
              <Link
                className="button button-primary justify-self-start"
                to="/studio"
              >
                Open Creator Studio
              </Link>
            </section>
          )
        }
      </ProfileQueryData>
    </div>
  );
}
