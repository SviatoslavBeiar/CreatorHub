// @vitest-environment jsdom
import { useState } from 'react';
import {
  cleanup,
  fireEvent,
  render,
  screen,
  within,
} from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { requestJson } from '@/shared/api/http-client';

import { publicPost } from './post-api';
import {
  compactDocument,
  postLength,
  readDocument,
  safePostLink,
  type PostBlock,
} from './post-model';
import { RichTextEditor, RichTextRenderer } from './rich-text';

vi.mock('@/shared/api/http-client', () => ({ requestJson: vi.fn() }));

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

describe('canonical post documents', () => {
  it('renders the supported formatting as semantic markup without interpreting text as HTML', () => {
    const literal = '<img src=x onerror=alert(1)>';
    const format: PostBlock[] = [
      { type: 'heading', level: 2, spans: [{ text: 'Field notes' }] },
      { type: 'quote', spans: [{ text: 'An italic passage', italic: true }] },
      {
        type: 'orderedList',
        items: [[{ text: 'A bold example', bold: true }]],
      },
      {
        type: 'unorderedList',
        items: [[{ text: 'Inline sample', code: true }]],
      },
      { type: 'paragraph', spans: [{ text: literal }] },
      { type: 'codeBlock', text: '<script>literal code</script>' },
    ];
    const { container } = render(<RichTextRenderer content={format} />);

    expect(
      screen.getByRole('heading', { name: 'Field notes', level: 2 }),
    ).toBeTruthy();
    expect(container.querySelector('blockquote em')?.textContent).toBe(
      'An italic passage',
    );
    expect(container.querySelector('ol li strong')?.textContent).toBe(
      'A bold example',
    );
    expect(container.querySelector('ul li code')?.textContent).toBe(
      'Inline sample',
    );
    expect(container.querySelector('pre code')?.textContent).toBe(
      '<script>literal code</script>',
    );
    expect(screen.getByText(literal)).toBeTruthy();
    expect(container.querySelector('img, script')).toBeNull();
  });

  it('allows only credential-free HTTPS links and protects the new browsing context', () => {
    const content: PostBlock[] = [
      {
        type: 'paragraph',
        spans: [
          { text: 'Safe source', href: 'https://example.test/guide' },
          { text: 'Unsafe scheme', href: 'javascript:example()' },
          { text: 'Unsafe user info', href: 'https://user:pass@example.test/' },
        ],
      },
    ];
    render(<RichTextRenderer content={content} />);
    const link = screen.getByRole('link', { name: 'Safe source' });
    expect(link.getAttribute('href')).toBe('https://example.test/guide');
    expect(link.getAttribute('rel')?.split(' ')).toEqual(
      expect.arrayContaining(['noopener', 'noreferrer']),
    );
    expect(screen.queryAllByRole('link')).toHaveLength(1);
    expect(screen.getByText('Unsafe scheme')).toBeTruthy();
    expect(screen.getByText('Unsafe user info')).toBeTruthy();
    expect(safePostLink('//example.test/guide')).toBeUndefined();
    expect(safePostLink('https://example.test\\unsafe')).toBeUndefined();
  });

  it('rejects unknown node types and malformed formatting but keeps literal code and Unicode length', () => {
    expect(() =>
      readDocument([{ type: 'html', text: '<p>unknown</p>' }]),
    ).toThrow('Unexpected post response');
    expect(() =>
      readDocument([
        { type: 'paragraph', spans: [{ text: 'unsafe option', bold: 'yes' }] },
      ]),
    ).toThrow('Unexpected post response');
    const content = readDocument([
      { type: 'paragraph', spans: [{ text: ' ' }] },
      { type: 'codeBlock', text: '🧪x' },
    ]);
    expect(postLength(content)).toBe(3);
    expect(compactDocument(content)).toEqual([
      { type: 'codeBlock', text: '🧪x' },
    ]);
  });

  it('converts an editor text selection into structured spans preserving adjacent text', () => {
    function Editor() {
      const [content, setContent] = useState<PostBlock[]>([]);
      return (
        <>
          <RichTextEditor content={content} onChange={setContent} />
          <section aria-label="Rendered draft">
            <RichTextRenderer content={content} />
          </section>
        </>
      );
    }

    render(<Editor />);
    const input = screen.getByRole<HTMLTextAreaElement>('textbox', {
      name: 'Post content 1',
    });
    fireEvent.change(input, { target: { value: 'before bold after' } });
    input.setSelectionRange(7, 11);
    fireEvent.click(screen.getByRole('button', { name: 'Bold' }));
    const rendered = screen.getByRole('region', { name: 'Rendered draft' });
    expect(rendered.querySelector('strong')?.textContent).toBe('bold');
    expect(rendered.textContent).toBe('before bold after');
    expect(within(rendered).getByText('after')).toBeTruthy();
  });
});

describe('viewer post response boundaries', () => {
  const summary = {
    id: '00cd3a74-2f65-45db-b290-c8418cd9d25a',
    title: 'Notes',
    slug: 'notes',
    teaser: 'The authored preview',
    audience: 'FOLLOWERS_ONLY',
    tags: [],
    publishedAt: '2026-01-15T10:00:00Z',
    creator: { slug: 'my-studio', displayName: 'Studio' },
    following: false,
  };

  it('drops any untrusted content on a locked response', async () => {
    vi.mocked(requestJson).mockResolvedValue({
      ...summary,
      access: 'LOCKED',
      content: [{ type: 'paragraph', spans: [{ text: 'Protected body' }] }],
    });
    const locked = await publicPost('my-studio', 'notes');
    expect(locked).toMatchObject({
      access: 'LOCKED',
      teaser: 'The authored preview',
    });
    expect(locked).not.toHaveProperty('content');
  });

  it('attaches the eligible viewer token and rejects an invalid authorized document', async () => {
    vi.mocked(requestJson).mockResolvedValue({
      ...summary,
      access: 'FULL_ACCESS',
      content: 'raw HTML',
    });
    await expect(
      publicPost('my-studio', 'notes', 'viewer-token'),
    ).rejects.toThrow('Unexpected post response');
    expect(requestJson).toHaveBeenCalledWith(
      '/v1/creators/my-studio/posts/notes',
      expect.objectContaining({
        headers: { Authorization: 'Bearer viewer-token' },
      }),
    );
  });
});
