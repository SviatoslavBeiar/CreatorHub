import { Link } from 'react-router';

import { PublicLayout } from '@/components/public-layout';
import { useAuth } from '@/features/auth/auth-context';

export function LandingPage() {
  const { state } = useAuth();
  const signedIn = state.status === 'authenticated';
  return (
    <PublicLayout>
      <section className="container hero">
        <div className="hero-copy">
          <p className="hero-category">A home for creator memberships</p>
          <h1>
            Make good work.
            <br />
            Grow together.
          </h1>
          <p>
            CreatorHub is building a place for independent creators and the
            people who want to keep their work going.
          </p>
          <div className="button-row">
            <Link
              className="button button-primary"
              to={signedIn ? '/dashboard' : '/register'}
            >
              {signedIn ? 'Open dashboard' : 'Join CreatorHub'}
            </Link>
          </div>
        </div>
        <div className="hero-art" aria-hidden="true">
          <div className="hero-orbit hero-orbit-one" />
          <div className="hero-orbit hero-orbit-two" />
          <div className="hero-orbit hero-orbit-three" />
          <div className="hero-mark">C</div>
          <div className="hero-art-caption">CreatorHub</div>
        </div>
      </section>
      <section
        className="membership-section"
        id="memberships"
        aria-labelledby="membership-title"
      >
        <div className="container">
          <div className="membership-heading">
            <h2 id="membership-title">
              Creative work, supported by its audience.
            </h2>
            <p>
              Explore creator profiles and try memberships and members-only
              content with Stripe Sandbox. No real money is charged.
            </p>
          </div>
          <div className="membership-grid">
            <article>
              <h3>For creators</h3>
              <p>
                Publish posts and offer recurring memberships. Choose whether
                each post is public, for followers, or for paid members.
              </p>
            </article>
            <article>
              <h3>For supporters</h3>
              <p>
                Try a Sandbox membership to read and play the work a creator
                shares with eligible members.
              </p>
            </article>
          </div>
        </div>
      </section>
    </PublicLayout>
  );
}
