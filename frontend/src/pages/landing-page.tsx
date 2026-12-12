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
          <h1>
            Independent work.
            <br />
            <span>Shared with you.</span>
          </h1>
          <p>
            Follow independent creators, support their work with a membership,
            and get closer to what they make.
          </p>
          <div className="button-row">
            <Link className="button button-primary" to="/discover/creators">
              Discover creators
            </Link>
            <Link
              className="button button-outline"
              to={signedIn ? '/dashboard' : '/register'}
            >
              {signedIn ? 'Open dashboard' : 'Join CreatorHub'}
            </Link>
          </div>
        </div>
        <figure className="hero-art">
          <img
            src="/images/printmaker.webp"
            srcSet="/images/printmaker-small.webp 620w, /images/printmaker.webp 1200w"
            sizes="(max-width: 48rem) calc(100vw - 2rem), (max-width: 80rem) 46vw, 600px"
            width={1200}
            height={900}
            fetchPriority="high"
            alt="A printmaker lifting a hand-printed coral and black design"
          />
          <figcaption>Illustration of the printmaking process</figcaption>
        </figure>
      </section>
      <section
        className="membership-section"
        id="memberships"
        aria-labelledby="membership-title"
      >
        <div className="container">
          <div className="membership-heading">
            <h2 id="membership-title">Make it. Follow it. Support it.</h2>
            <p>
              CreatorHub’s checkout runs in Stripe Sandbox. You can try
              memberships without a real charge.
            </p>
          </div>
          <div className="membership-grid">
            <article>
              <h3>For creators</h3>
              <p>
                Publish your work, set up recurring memberships, and choose what
                to share with followers and paying members.
              </p>
              <Link
                className="text-link"
                to={
                  signedIn && state.user.roles.includes('CREATOR')
                    ? '/studio'
                    : '/become-a-creator'
                }
              >
                {signedIn && state.user.roles.includes('CREATOR')
                  ? 'Open Creator Studio'
                  : 'Become a creator'}
              </Link>
            </article>
            <article>
              <h3>For supporters</h3>
              <p>
                Follow the work you love for free, or join a creator’s
                membership to access the posts and media they share with
                members.
              </p>
              <Link className="text-link" to="/discover/creators">
                Explore creator pages
              </Link>
            </article>
          </div>
        </div>
      </section>
    </PublicLayout>
  );
}
