import { useState, type ReactNode } from 'react';

import { Button } from '@/components/button';
import { CreatorPagination } from '@/features/creator/creator-ui';
import { ProfileQueryData } from '@/features/profile/profile-ui';

import {
  categoryLabels,
  isMediaCategory,
  mediaCategories,
  type MediaCategory,
  type MediaFile,
} from './media-api';
import { useMediaLibrary } from './media-queries';
import { mediaError } from './media-display';

export function MediaLibraryResults({
  show,
  children,
  empty = 'No files found.',
}: {
  show: 'grid' | 'picker';
  children: (file: MediaFile) => ReactNode;
  empty?: string;
}) {
  const [page, setPage] = useState(0);
  const [category, setCategory] = useState<MediaCategory | ''>('');
  const [search, setSearch] = useState('');
  const [query, setQuery] = useState('');
  const files = useMediaLibrary(page, category, query);

  return (
    <div className="media-library-results">
      <form
        className="media-search"
        onSubmit={(event) => {
          event.preventDefault();
          setQuery(search.trim());
          setPage(0);
        }}
      >
        <label className="staff-field">
          Filter by category
          <select
            value={category}
            onChange={(event) => {
              const value = event.currentTarget.value;
              setCategory(isMediaCategory(value) ? value : '');
              setPage(0);
            }}
          >
            <option value="">All categories</option>
            {mediaCategories.map((value) => (
              <option value={value} key={value}>
                {categoryLabels[value]}
              </option>
            ))}
          </select>
        </label>
        <label className="staff-field">
          Search filenames
          <input
            type="search"
            maxLength={100}
            value={search}
            onChange={(event) => setSearch(event.currentTarget.value)}
          />
        </label>
        <Button type="submit" className="button-outline">
          Search
        </Button>
      </form>
      <ProfileQueryData
        query={files}
        loading="Loading media library…"
        formatFailure={mediaError}
      >
        {(result) => (
          <>
            {result.items.length ? (
              <ul
                className={
                  show === 'grid' ? 'media-library-grid' : 'media-picker-grid'
                }
              >
                {result.items.map((file) => (
                  <li key={file.id}>{children(file)}</li>
                ))}
              </ul>
            ) : (
              <p>{empty}</p>
            )}
            <CreatorPagination
              {...result}
              update={setPage}
              label="Media library pages"
            />
          </>
        )}
      </ProfileQueryData>
    </div>
  );
}
