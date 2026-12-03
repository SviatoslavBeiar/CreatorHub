// @vitest-environment jsdom
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import type { Attachment, MediaFile } from './media-api';
import { AuthorizedMedia, PostAttachments } from './media-delivery';
import { MediaUploader } from './media-ui';

const mocks = vi.hoisted(() => ({
  quota: vi.fn(),
  upload: vi.fn(),
}));

vi.mock('@/features/auth/auth-context', () => ({
  useAuth: () => ({ state: { status: 'guest' } }),
}));

vi.mock('./media-queries', () => ({
  useMediaQuota: mocks.quota,
  useMediaUpload: mocks.upload,
}));

const image: MediaFile = {
  id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
  category: 'IMAGE',
  displayName: 'public-image.png',
  contentType: 'image/png',
  sizeBytes: 96,
  width: 12,
  height: 8,
  hasThumbnail: true,
  createdAt: '2026-01-15T10:00:00Z',
  updatedAt: '2026-01-15T10:00:00Z',
};
const attachment: Attachment = {
  id: '15aaaef0-c152-4a43-92d3-699835272369',
  media: image,
  caption: 'An intentionally shared image',
  altText: 'A deep violet sample',
};
const post = { creatorSlug: 'media-fixture', postSlug: 'test-post' };
const source = { ...post, attachmentId: attachment.id };
const contentPath = `/api/v1/creators/${post.creatorSlug}/posts/${post.postSlug}/media/${attachment.id}/content`;

function grant(url = contentPath) {
  return Response.json({
    url,
    expiresAt: new Date(Date.now() + 300_000).toISOString(),
  });
}

function withQuery(component: React.ReactNode) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={client}>{component}</QueryClientProvider>,
  );
}

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  mocks.quota.mockReset();
  mocks.upload.mockReset();
});

describe('same-origin authorized media delivery', () => {
  it('uses the post-scoped grant and renders the authored alternative text', async () => {
    const fetcher = vi.fn<typeof fetch>(async () => grant());
    vi.stubGlobal('fetch', fetcher);
    withQuery(<PostAttachments attachments={[attachment]} publicPost={post} />);
    const rendered = await screen.findByRole('img', {
      name: attachment.altText,
    });
    expect(rendered.getAttribute('src')).toBe(contentPath);
    expect(screen.getByText(attachment.caption)).toBeTruthy();
    expect(fetcher.mock.calls.map(([url]) => url)).toEqual([
      contentPath.replace(/\/content$/, '/access'),
    ]);
  });

  it('never applies an unrelated or external delivery URL', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => grant('https://outside.test/content')),
    );
    withQuery(<AuthorizedMedia file={image} source={source} />);
    expect(
      await screen.findByRole('button', { name: 'Retry media' }),
    ).toBeTruthy();
    expect(screen.queryByRole('img')).toBeNull();
  });

  it('automatically renews a failed media grant only once', async () => {
    const fetcher = vi.fn(async () => grant());
    vi.stubGlobal('fetch', fetcher);
    withQuery(<AuthorizedMedia file={image} source={source} />);
    fireEvent.error(
      await screen.findByRole('img', { name: image.displayName }),
    );
    await waitFor(() => expect(fetcher).toHaveBeenCalledTimes(2));
    fireEvent.error(
      await screen.findByRole('img', { name: image.displayName }),
    );
    expect(
      await screen.findByRole('button', { name: 'Retry media' }),
    ).toBeTruthy();
    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it('requests a document grant only after the viewer chooses Download', async () => {
    const fetcher = vi.fn(async () => grant());
    const click = vi
      .spyOn(HTMLAnchorElement.prototype, 'click')
      .mockImplementation(() => {});
    vi.stubGlobal('fetch', fetcher);
    const document = {
      ...image,
      category: 'DOCUMENT' as const,
      displayName: 'notes.txt',
    };
    withQuery(<AuthorizedMedia file={document} source={source} />);
    expect(fetcher).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Download notes.txt' }));
    await waitFor(() => expect(click).toHaveBeenCalledTimes(1));
    expect(fetcher).toHaveBeenCalledTimes(1);
  });
});

describe('media upload feedback', () => {
  it('enforces the server-advertised size limit before uploading', () => {
    const mutateAsync = vi.fn();
    mocks.quota.mockReturnValue({ data: { limits: { IMAGE: 3 } } });
    mocks.upload.mockReturnValue({ isPending: false, mutateAsync });
    render(<MediaUploader />);
    fireEvent.change(screen.getByLabelText('Choose media file'), {
      target: {
        files: [new File(['1234'], 'test.png', { type: 'image/png' })],
      },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Upload file' }));
    expect(
      screen.getByText('Choose a file larger than zero and at most 3 B.'),
    ).toBeTruthy();
    expect(mutateAsync).not.toHaveBeenCalled();
  });

  it('reports real transfer progress and distinguishes processing from completion', async () => {
    type Progress = (input: { sent: number; total: number }) => void;
    let progress: Progress | undefined;
    let finish: ((result: MediaFile) => void) | undefined;
    let inFlight = false;
    const mutateAsync = vi.fn(
      ({ options }: { options: { onProgress: Progress } }) => {
        progress = options.onProgress;
        inFlight = true;
        return new Promise<MediaFile>((resolve) => {
          finish = resolve;
        });
      },
    );
    mocks.quota.mockReturnValue({ data: { limits: { IMAGE: 1024 } } });
    mocks.upload.mockImplementation(() => ({
      isPending: inFlight,
      mutateAsync,
    }));
    render(<MediaUploader />);
    fireEvent.change(screen.getByLabelText('Choose media file'), {
      target: {
        files: [new File(['1234'], 'test.png', { type: 'image/png' })],
      },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Upload file' }));
    act(() => progress?.({ sent: 5, total: 10 }));
    expect(screen.getByText('Uploading 50%')).toBeTruthy();
    act(() => progress?.({ sent: 10, total: 10 }));
    expect(screen.getByText(/validating and storing file/i)).toBeTruthy();
    expect(screen.queryByText(`${image.displayName} is ready.`)).toBeNull();
    await act(async () => {
      inFlight = false;
      finish?.(image);
    });
    expect(screen.getByText(`${image.displayName} is ready.`)).toBeTruthy();
  });
});
