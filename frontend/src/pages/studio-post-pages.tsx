import {
  Link,
  useNavigate,
  useOutletContext,
  useParams,
  useSearchParams,
} from 'react-router';

import type { OwnerCreator } from '@/features/creator/creator-api';
import { CreatorPagination } from '@/features/creator/creator-ui';
import { PostAttachments } from '@/features/media/media-delivery';
import { PostActions, PostReadiness } from '@/features/post/post-actions';
import { PostDate, PostTags } from '@/features/post/post-cards';
import { PostEditor } from '@/features/post/post-editor';
import { postError } from '@/features/post/post-errors';
import {
  audienceLabels,
  isPostStatus,
  statusLabels,
  statuses,
} from '@/features/post/post-model';
import { useOwnerPost, usePostWorkspace } from '@/features/post/post-queries';
import { RichTextRenderer } from '@/features/post/rich-text';
import { ProfileQueryData } from '@/features/profile/profile-ui';

const root = '/studio/posts';

function BackToPosts() {
  return (
    <Link className="text-link justify-self-start" to={root}>
      Back to posts
    </Link>
  );
}

export function StudioPostsPage() {
  const [parameters, setParameters] = useSearchParams();
  const rawStatus = parameters.get('status');
  const status = isPostStatus(rawStatus) ? rawStatus : '';
  const rawPage = Number(parameters.get('page'));
  const page =
    Number.isSafeInteger(rawPage) && rawPage >= 0 && rawPage <= 100_000
      ? rawPage
      : 0;
  const query = usePostWorkspace(page, status);
  return (
    <>
      <header className="page-heading page-actions">
        <div>
          <h1>Posts</h1>
          <p>
            Write for your creator timeline and choose who can read each post.
          </p>
        </div>
        <Link className="button button-primary" to={`${root}/new`}>
          Create post
        </Link>
      </header>
      <label className="staff-field post-filter">
        Post status
        <select
          value={status}
          onChange={(event) => {
            const next = event.currentTarget.value;
            setParameters(next ? { status: next } : {});
          }}
        >
          <option value="">All statuses</option>
          {statuses.map((value) => (
            <option value={value} key={value}>
              {statusLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <ProfileQueryData
        query={query}
        loading="Loading posts…"
        formatFailure={postError}
      >
        {(result) => (
          <>
            {result.items.length === 0 && (
              <p className="surface">
                {status
                  ? 'No posts match this status.'
                  : 'No posts yet. Create a draft to start writing.'}
              </p>
            )}
            {result.items.map((post) => (
              <article
                className="surface post-workspace-row"
                data-studio-status={post.status}
                key={post.id}
                aria-label={post.title}
              >
                <div className="staff-list-heading">
                  <h2>{post.title}</h2>
                  <div className="post-meta">
                    <span className="badge">{statusLabels[post.status]}</span>
                    <span className="badge">
                      {audienceLabels[post.audience]}
                    </span>
                  </div>
                </div>
                <p className="muted">
                  Updated <PostDate value={post.updatedAt} />
                  {post.publishedAt && (
                    <>
                      {' '}
                      · Published <PostDate value={post.publishedAt} />
                    </>
                  )}
                </p>
                <div className="button-row">
                  {post.status !== 'ARCHIVED' && (
                    <Link
                      className="button button-outline"
                      to={`${root}/${post.id}/edit`}
                    >
                      Edit post
                    </Link>
                  )}
                  <Link
                    className="button button-outline"
                    to={`${root}/${post.id}/preview`}
                  >
                    Preview post
                  </Link>
                </div>
                <PostActions post={post} />
              </article>
            ))}
            <CreatorPagination
              {...result}
              label="Post workspace pages"
              update={(next) => {
                const search = new URLSearchParams(parameters);
                if (next) search.set('page', String(next));
                else search.delete('page');
                setParameters(search);
              }}
            />
          </>
        )}
      </ProfileQueryData>
    </>
  );
}

export function NewPostPage() {
  const creator = useOutletContext<OwnerCreator>();
  const navigate = useNavigate();
  return (
    <>
      <BackToPosts />
      <header className="page-heading">
        <h1>Create post</h1>
        <p>Save a private draft before previewing or publishing.</p>
      </header>
      <PostEditor
        creatorSlug={creator.slug}
        onDelete={() => void navigate(root)}
      />
    </>
  );
}

export function EditPostPage() {
  const { postId = '' } = useParams();
  const creator = useOutletContext<OwnerCreator>();
  const navigate = useNavigate();
  const query = useOwnerPost(postId);
  return (
    <>
      <BackToPosts />
      <header className="page-heading">
        <h1>Edit post</h1>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading post…"
        formatFailure={postError}
      >
        {(post) => (
          <PostEditor
            key={post.id}
            initial={post}
            creatorSlug={creator.slug}
            onDelete={() => void navigate(root)}
            reload={async () => {
              const result = await query.refetch();
              if (result.isError) throw result.error;
              if (!result.data) throw new Error('Latest post is unavailable.');
              return result.data;
            }}
          />
        )}
      </ProfileQueryData>
    </>
  );
}

export function PostPreviewPage() {
  const { postId = '' } = useParams();
  const navigate = useNavigate();
  const query = useOwnerPost(postId);
  return (
    <>
      <BackToPosts />
      <header className="page-heading">
        <h1>Private post preview</h1>
        <p>This preview shows the full saved post for its owner.</p>
      </header>
      <ProfileQueryData
        query={query}
        loading="Loading post preview…"
        formatFailure={postError}
      >
        {(post) => (
          <>
            <article className="surface post-reader">
              <div className="post-meta">
                <span className="badge">{statusLabels[post.status]}</span>
                <span className="badge">{audienceLabels[post.audience]}</span>
              </div>
              <h2>{post.title}</h2>
              {post.teaser && (
                <p className="post-teaser">
                  <strong>Public teaser:</strong> {post.teaser}
                </p>
              )}
              <PostTags tags={post.tags} />
              {post.content.length ? (
                <RichTextRenderer content={post.content} />
              ) : (
                <p>No body content has been saved yet.</p>
              )}
              <PostAttachments attachments={post.attachments} />
            </article>
            <section className="surface">
              {post.status !== 'ARCHIVED' && (
                <Link
                  className="button button-outline"
                  to={`${root}/${post.id}/edit`}
                >
                  Edit post
                </Link>
              )}
              <PostActions post={post} onDelete={() => void navigate(root)} />
            </section>
            <PostReadiness missing={post.readiness} />
          </>
        )}
      </ProfileQueryData>
    </>
  );
}
