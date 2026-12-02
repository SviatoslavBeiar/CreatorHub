import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { PublicLayout } from '@/components/public-layout';
import { ProfileImageView } from '@/features/profile/profile-images';
import { usePeopleSearch } from '@/features/profile/profile-queries';
import { ProfileQueryData } from '@/features/profile/profile-ui';

function pageNumber(value: string | null) {
  if (!value || !/^\d+$/.test(value)) return 0;
  const result = Number(value);
  return result <= 2_147_483_647 ? result : 0;
}

export function DiscoverPeoplePage() {
  const [parameters, setParameters] = useSearchParams();
  const [error, setError] = useState('');
  const term = parameters.get('q')?.trim() ?? '';
  const page = pageNumber(parameters.get('page'));
  const query = usePeopleSearch(term, page);
  const valid = term.length >= 2 && term.length <= 100;

  return (
    <PublicLayout>
      <div className="container profile-public-area">
        <div className="page-stack profile-page">
          <header className="page-heading">
            <h1>Discover people</h1>
            <p>Find visible CreatorHub profiles by name or username.</p>
          </header>
          <section className="surface" aria-label="Search for profiles">
            <form
              key={term}
              className="profile-discovery-form"
              onSubmit={(event) => {
                event.preventDefault();
                const term = new FormData(event.currentTarget).get('q');
                const trimmed = typeof term === 'string' ? term.trim() : '';
                if (trimmed.length > 100 || trimmed.length === 1) {
                  setError('Enter 2 to 100 characters to search.');
                  return;
                }
                setError('');
                setParameters(trimmed ? { q: trimmed } : {});
              }}
            >
              <label className="staff-field">
                Search people
                <input
                  type="search"
                  defaultValue={term}
                  name="q"
                  maxLength={100}
                  placeholder="Name or username"
                />
              </label>
              <Button className="button-primary" type="submit">
                Search
              </Button>
            </form>
            {(error || (term && !valid)) && (
              <FeedbackMessage error>
                {error || 'Enter 2 to 100 characters to search.'}
              </FeedbackMessage>
            )}
          </section>
          {!term && (
            <p className="muted">Enter a name or username to get started.</p>
          )}
          {valid && (
            <ProfileQueryData query={query} loading="Searching people…">
              {(result) => {
                const pages = Math.max(
                  1,
                  Math.ceil(result.total / result.size),
                );
                return (
                  <section
                    className="profile-results"
                    aria-label="Search results"
                  >
                    {result.items.length === 0 ? (
                      <p className="surface">No profiles found.</p>
                    ) : (
                      <ul className="profile-result-grid">
                        {result.items.map((profile) => (
                          <li
                            className="surface profile-result"
                            key={profile.username}
                          >
                            <Link
                              className="profile-result-link"
                              to={`/u/${encodeURIComponent(profile.username)}`}
                            >
                              <ProfileImageView
                                url={profile.avatarUrl}
                                purpose="avatar"
                                name={profile.displayName}
                              />
                              <span>
                                <strong>{profile.displayName}</strong>
                                <small>@{profile.username}</small>
                              </span>
                            </Link>
                            {profile.bio && (
                              <p className="muted">{profile.bio}</p>
                            )}
                          </li>
                        ))}
                      </ul>
                    )}
                    {(pages > 1 || result.page > 0) && (
                      <nav
                        className="staff-pagination"
                        aria-label="People search pages"
                      >
                        <Button
                          className="button-outline"
                          disabled={result.page === 0}
                          onClick={() =>
                            setParameters({
                              q: term,
                              page: String(result.page - 1),
                            })
                          }
                        >
                          Previous
                        </Button>
                        <span>
                          Page {result.page + 1} of {pages}
                        </span>
                        <Button
                          className="button-outline"
                          disabled={result.page + 1 >= pages}
                          onClick={() =>
                            setParameters({
                              q: term,
                              page: String(result.page + 1),
                            })
                          }
                        >
                          Next
                        </Button>
                      </nav>
                    )}
                  </section>
                );
              }}
            </ProfileQueryData>
          )}
        </div>
      </div>
    </PublicLayout>
  );
}
