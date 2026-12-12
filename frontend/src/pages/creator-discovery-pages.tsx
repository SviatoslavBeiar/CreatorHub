import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { PublicLayout } from '@/components/public-layout';
import type {
  Category,
  CreatorFilters,
  CreatorSort,
} from '@/features/creator/creator-api';
import { creatorErrorMessage } from '@/features/creator/creator-errors';
import {
  useCreatorCategories,
  useCreatorDiscovery,
  useFollowing,
} from '@/features/creator/creator-queries';
import { CreatorCard, CreatorPagination } from '@/features/creator/creator-ui';
import { FollowButton } from '@/features/creator/follow-button';
import { ProfileQueryData } from '@/features/profile/profile-ui';
import '@/styles/public-experience.css';

function pageNumber(value: string | null) {
  if (!value || !/^\d+$/.test(value)) return 0;
  const result = Number(value);
  return result <= 2_147_483_647 ? result : 0;
}

function sortValue(value: unknown): CreatorSort {
  return value === 'followers' || value === 'name' ? value : 'recent';
}

function readFilters(params: URLSearchParams): CreatorFilters {
  return {
    q: params.get('q')?.trim() || undefined,
    category: params.get('category') || undefined,
    sort: sortValue(params.get('sort')),
    page: pageNumber(params.get('page')),
  };
}

function DiscoveryFilters({ categories }: { categories: Category[] }) {
  const [params, setParams] = useSearchParams();
  const [error, setError] = useState('');
  const filters = readFilters(params);
  const enteredInvalid =
    filters.q && (filters.q.length < 2 || filters.q.length > 100);
  return (
    <section className="creator-filter-panel" aria-label="Filter creators">
      <form
        className="creator-filter-form"
        key={JSON.stringify([filters.q, filters.category, filters.sort])}
        onSubmit={(event) => {
          event.preventDefault();
          const form = new FormData(event.currentTarget);
          const value = form.get('q');
          const q = typeof value === 'string' ? value.trim() : '';
          if (q && (q.length < 2 || q.length > 100)) {
            setError('Enter 2 to 100 characters to search.');
            return;
          }
          const sort = sortValue(form.get('sort'));
          const category = form.get('category');
          const next = new URLSearchParams();
          if (q) next.set('q', q);
          if (sort !== 'recent') next.set('sort', sort);
          if (typeof category === 'string' && category)
            next.set('category', category);
          setError('');
          setParams(next);
        }}
      >
        <label className="staff-field">
          Search creators
          <input
            type="search"
            name="q"
            maxLength={100}
            defaultValue={filters.q}
            placeholder="Creator name or slug"
            aria-invalid={Boolean(error || enteredInvalid)}
            aria-describedby={
              error || enteredInvalid ? 'creator-search-error' : undefined
            }
          />
        </label>
        <label className="staff-field">
          Category
          <select name="category" defaultValue={filters.category ?? ''}>
            <option value="">All categories</option>
            {categories.map((category) => (
              <option key={category.id} value={category.slug}>
                {category.name}
              </option>
            ))}
          </select>
        </label>
        <label className="staff-field">
          Sort by
          <select name="sort" defaultValue={filters.sort}>
            <option value="recent">Newest</option>
            <option value="name">Name</option>
            <option value="followers">Most followed</option>
          </select>
        </label>
        <Button className="button-primary" type="submit">
          Apply filters
        </Button>
      </form>
      {(error || enteredInvalid) && (
        <div id="creator-search-error">
          <FeedbackMessage error>
            {error || 'Enter 2 to 100 characters to search.'}
          </FeedbackMessage>
        </div>
      )}
    </section>
  );
}

export function CreatorDiscoveryPage() {
  const [parameters, setParameters] = useSearchParams();
  const filters = readFilters(parameters);
  const categories = useCreatorCategories();
  const discovery = useCreatorDiscovery(filters);
  const canSearch =
    !filters.q || (filters.q.length >= 2 && filters.q.length <= 100);
  return (
    <PublicLayout>
      <div className="container creator-discovery">
        <div className="page-stack">
          <header className="page-heading creator-discovery-heading">
            <h1>Discover creators</h1>
            <p>
              Explore independent work. Follow the people whose posts you want
              to see in your feed.
            </p>
          </header>
          <ProfileQueryData
            query={categories}
            loading="Loading creator categories…"
            formatFailure={creatorErrorMessage}
          >
            {(items) => <DiscoveryFilters categories={items} />}
          </ProfileQueryData>
          {canSearch && (
            <ProfileQueryData
              query={discovery}
              loading="Loading creators…"
              formatFailure={creatorErrorMessage}
            >
              {(result) => (
                <section
                  className="profile-results"
                  aria-label="Creator results"
                >
                  {result.items.length === 0 ? (
                    <div className="creator-results-empty">
                      <h2>No creators match these filters.</h2>
                      <p>Try a different name or category.</p>
                      <Link
                        className="button button-outline"
                        to="/discover/creators"
                      >
                        Clear filters
                      </Link>
                    </div>
                  ) : (
                    <div className="profile-result-grid">
                      {result.items.map((creator) => (
                        <CreatorCard key={creator.id} creator={creator} />
                      ))}
                    </div>
                  )}
                  <CreatorPagination
                    {...result}
                    update={(page) =>
                      setParameters((current) => {
                        const next = new URLSearchParams(current);
                        if (page) next.set('page', String(page));
                        else next.delete('page');
                        return next;
                      })
                    }
                  />
                </section>
              )}
            </ProfileQueryData>
          )}
        </div>
      </div>
    </PublicLayout>
  );
}

export function FollowingPage() {
  const [parameters, setParameters] = useSearchParams();
  const page = pageNumber(parameters.get('page'));
  const following = useFollowing(page);
  return (
    <div className="page-stack profile-page creator-following">
      <header className="page-heading">
        <h1>Following</h1>
        <p>Published pages from the creators you follow.</p>
        <Link className="button button-outline justify-self-start" to="/feed">
          Open following feed
        </Link>
      </header>
      <ProfileQueryData
        query={following}
        loading="Loading followed creators…"
        formatFailure={creatorErrorMessage}
      >
        {(result) => (
          <>
            {result.items.length === 0 ? (
              <section className="creator-results-empty">
                <h2>
                  {result.page === 0
                    ? 'You are not following any available creators yet.'
                    : 'No creators remain on this page.'}
                </h2>
                <Link
                  className="button button-outline justify-self-start"
                  to="/discover/creators"
                >
                  Discover creators
                </Link>
              </section>
            ) : (
              <div className="profile-result-grid">
                {result.items.map((creator) => (
                  <CreatorCard
                    key={creator.id}
                    creator={creator}
                    action={<FollowButton slug={creator.slug} following />}
                  />
                ))}
              </div>
            )}
            <CreatorPagination
              {...result}
              update={(next) =>
                setParameters(next ? { page: String(next) } : {})
              }
            />
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}
