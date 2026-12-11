// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import type { ReactNode } from 'react';
import { afterEach, expect, it, vi } from 'vitest';

import type { Account } from '@/features/auth/auth-api';
import { AuthProvider } from '@/features/auth/auth-provider';
import { createAuthStore } from '@/features/auth/auth-store';
import { SavedPostsPage } from '@/pages/saved-posts-page';
import { Discussion } from './discussion';
import { useEngagement } from './engagement-queries';
import { PostEngagementBar } from './post-engagement';

const postId = '87416aba-420c-47fc-9e7a-810416697279';
const postPath = '/c/creator/posts/example';
const viewer: Account = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  email: 'member@example.test',
  username: 'test_member',
  displayName: 'Test Member',
  roles: ['USER'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: '2026-03-01T10:00:00Z',
};

function Bar({ fullAccess }: { fullAccess: boolean }) {
  const { data } = useEngagement([postId]);
  return (
    <PostEngagementBar
      postId={postId}
      postPath={postPath}
      fullAccess={fullAccess}
      status={data?.[0]}
    />
  );
}

function mount(
  handler: (url: URL, init?: RequestInit) => Response | Promise<Response>,
  fullAccess = true,
  user: Account | null = viewer,
  content: ReactNode = <Bar fullAccess={fullAccess} />,
) {
  const fetcher = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input, 'http://127.0.0.1:3000');
    if (url.pathname === '/api/v1/auth/csrf')
      return Response.json({ token: 'test-csrf' });
    if (url.pathname === '/api/v1/auth/refresh') {
      return user
        ? Response.json({ accessToken: 'test-bearer', expiresIn: 900, user })
        : Response.json({ code: 'invalid_session' }, { status: 401 });
    }
    if (url.pathname === '/api/v1/auth/me' && user) return Response.json(user);
    return handler(url, init);
  });
  vi.stubGlobal('fetch', fetcher);
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const store = createAuthStore(() => client.clear());
  render(
    <QueryClientProvider client={client}>
      <AuthProvider store={store}>
        <MemoryRouter>{content}</MemoryRouter>
      </AuthProvider>
    </QueryClientProvider>,
  );
  return { fetcher };
}

function summary(liked = false, bookmarked = false) {
  return Response.json([
    { postId, liked, bookmarked, likeCount: liked ? 5 : 4, commentCount: 2 },
  ]);
}

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it('optimistically likes once while pending and reconciles with the server', async () => {
  let release!: () => void;
  let liked = false;
  const pending = new Promise<void>((resolve) => {
    release = resolve;
  });
  const mutation = vi.fn();
  mount(async (url, init) => {
    if (url.pathname.endsWith('/like')) {
      mutation(init?.method);
      expect(new Headers(init?.headers).get('X-XSRF-TOKEN')).toBe('test-csrf');
      await pending;
      liked = init?.method === 'PUT';
      return new Response(null, { status: 204 });
    }
    expect(url.searchParams.getAll('postId')).toEqual([postId]);
    return summary(liked);
  });
  fireEvent.click(await screen.findByRole('button', { name: 'Like post' }));
  const unlike = await screen.findByRole<HTMLButtonElement>('button', {
    name: 'Unlike post',
  });
  expect(unlike.textContent).toContain('5');
  fireEvent.click(unlike);
  expect(mutation).toHaveBeenCalledExactlyOnceWith('PUT');
  release();
  await waitFor(() => expect(unlike.disabled).toBe(false));
  fireEvent.click(unlike);
  await screen.findByRole('button', { name: 'Like post' });
  await waitFor(() =>
    expect(mutation.mock.calls).toEqual([['PUT'], ['DELETE']]),
  );
});

it('rolls back a rejected optimistic like and respects Retry-After', async () => {
  const mutation = vi.fn();
  mount((url) => {
    if (!url.pathname.endsWith('/like')) return summary();
    mutation();
    return Response.json(
      { code: 'engagement_rate_limited' },
      {
        status: 429,
        headers: {
          'Retry-After': '8',
          'Content-Type': 'application/problem+json',
        },
      },
    );
  });
  fireEvent.click(await screen.findByRole('button', { name: 'Like post' }));
  await screen.findByText(/too many requests/i);
  const button = screen.getByRole<HTMLButtonElement>('button', {
    name: 'Like post',
  });
  expect(button.textContent).toContain('4');
  expect(button.disabled).toBe(true);
  fireEvent.click(button);
  expect(mutation).toHaveBeenCalledOnce();
});

it('allows a private bookmark on a locked offer without rendering likes or discussion counts', async () => {
  let bookmarked = false;
  mount((url, init) => {
    if (url.pathname.endsWith('/bookmark')) {
      bookmarked = init?.method === 'PUT';
      return new Response(null, { status: 204 });
    }
    return Response.json([{ postId, liked: false, bookmarked }]);
  }, false);
  fireEvent.click(await screen.findByRole('button', { name: 'Save post' }));
  const remove = await screen.findByRole<HTMLButtonElement>('button', {
    name: 'Remove bookmark',
  });
  expect(remove.getAttribute('aria-pressed')).toBe('true');
  expect(screen.queryByRole('button', { name: 'Like post' })).toBeNull();
  expect(screen.queryByRole('link', { name: /comments/ })).toBeNull();
  await waitFor(() => expect(remove.disabled).toBe(false));
  fireEvent.click(remove);
  await screen.findByRole('button', { name: 'Save post' });
});

it('prompts a guest to sign in and makes no authenticated discussion request for locked content', async () => {
  const { fetcher } = mount(
    () => Response.json([{ postId, liked: false, bookmarked: false }]),
    false,
    null,
  );
  expect(
    await screen.findByRole('link', { name: 'Sign in to save' }),
  ).not.toBeNull();
  expect(screen.queryByRole('button', { name: 'Save post' })).toBeNull();
  expect(fetcher.mock.calls.some(([url]) => url.includes('/comments'))).toBe(
    false,
  );
});

const rootId = 'c0d95aea-0f38-47c6-8240-b09af4a109ab';
const root = {
  id: rootId,
  parentId: null,
  body: '<script>Readable text only</script>',
  status: 'VISIBLE',
  author: { displayName: 'Community member' },
  createdAt: viewer.createdAt,
  editedAt: null,
  version: 0,
  likeCount: 0,
  liked: false,
  replyCount: 1,
  canEdit: true,
  canDelete: true,
  canReply: true,
  canHide: false,
  canRestore: false,
  canPin: false,
  pinned: true,
};

it('renders pinned text safely, loads replies on demand, and clears discussion on access loss', async () => {
  const replies = vi.fn();
  let allowed = true;
  mount(
    (url) => {
      if (!allowed)
        return Response.json(
          { code: 'engagement_not_found' },
          {
            status: 404,
            headers: { 'Content-Type': 'application/problem+json' },
          },
        );
      if (url.pathname.endsWith('/replies')) {
        replies();
        return Response.json({
          items: [
            {
              ...root,
              id: postId,
              parentId: rootId,
              body: 'A threaded reply',
              pinned: false,
            },
          ],
          pinned: null,
          page: 0,
          size: 20,
          total: 1,
        });
      }
      return Response.json({
        items: [],
        pinned: root,
        page: 0,
        size: 20,
        total: 0,
      });
    },
    true,
    viewer,
    <Discussion postId={postId} postPath={postPath} recheckAccess={vi.fn()} />,
  );
  expect(await screen.findByText(root.body)).not.toBeNull();
  expect(document.querySelector('script')).toBeNull();
  expect(screen.getByText('Pinned')).not.toBeNull();
  expect(replies).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: 'View replies (1)' }));
  expect(await screen.findByText('A threaded reply')).not.toBeNull();
  allowed = false;
  fireEvent.change(screen.getByLabelText('Sort comments'), {
    target: { value: 'OLDEST' },
  });
  expect(await screen.findByText('Discussion is unavailable.')).not.toBeNull();
  expect(screen.queryByText(root.body)).toBeNull();
  expect(screen.queryByText('A threaded reply')).toBeNull();
});

it('rejects empty comment text before submitting and sends a stable logical ID after retry', async () => {
  const posted = vi.fn();
  mount(
    (url, init) => {
      if (url.pathname.endsWith('/comments') && init?.method === 'POST') {
        posted(init.body);
        return posted.mock.calls.length === 1
          ? new Response(null, { status: 503 })
          : Response.json(root, { status: 201 });
      }
      return Response.json({
        items: [],
        pinned: null,
        page: 0,
        size: 20,
        total: 0,
      });
    },
    true,
    viewer,
    <Discussion postId={postId} postPath={postPath} recheckAccess={vi.fn()} />,
  );
  const button = await screen.findByRole('button', { name: 'Post comment' });
  fireEvent.click(button);
  expect(await screen.findByText(/enter a comment between/i)).not.toBeNull();
  expect(posted).not.toHaveBeenCalled();
  fireEvent.change(screen.getByLabelText('Write a comment'), {
    target: { value: ' A comment for retry ' },
  });
  fireEvent.click(button);
  await screen.findByText('Something went wrong. Try again.');
  fireEvent.click(button);
  await waitFor(() => expect(posted).toHaveBeenCalledTimes(2));
  expect(posted.mock.calls[0]?.[0]).toBe(posted.mock.calls[1]?.[0]);
});

it('shows only safe locked metadata and lets the owner remove an unavailable bookmark', async () => {
  const missingPost = '32224125-92ac-4762-be2e-33a5c1a93274';
  let removed = false;
  mount(
    (url, init) => {
      if (
        url.pathname.endsWith(`/${missingPost}/bookmark`) &&
        init?.method === 'DELETE'
      ) {
        removed = true;
        return new Response(null, { status: 204 });
      }
      const items = [
        {
          postId,
          savedAt: viewer.createdAt,
          post: {
            id: postId,
            slug: 'example',
            title: 'Locked paid article',
            teaser: 'Safe teaser',
            audience: 'MEMBERS_ONLY',
            publishedAt: viewer.createdAt,
            creator: { slug: 'creator', displayName: 'Creator' },
            fullAccess: false,
          },
        },
        ...(removed
          ? []
          : [{ postId: missingPost, savedAt: viewer.createdAt, post: null }]),
      ];
      return Response.json({ items, page: 0, size: 20, total: items.length });
    },
    true,
    viewer,
    <SavedPostsPage />,
  );
  expect(
    await screen.findByRole('link', { name: 'Locked paid article' }),
  ).not.toBeNull();
  expect(screen.getByText('Safe teaser')).not.toBeNull();
  const unavailable = screen
    .getByRole('heading', { name: 'Post unavailable' })
    .closest('article');
  const remove = unavailable?.querySelector('button');
  expect(remove).toBeTruthy();
  if (remove) fireEvent.click(remove);
  await waitFor(() =>
    expect(
      screen.queryByRole('heading', { name: 'Post unavailable' }),
    ).toBeNull(),
  );
});
