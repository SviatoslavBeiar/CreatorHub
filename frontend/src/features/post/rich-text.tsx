import { useId, useRef, useState, type ReactNode } from 'react';

import { Button } from '@/components/button';
import {
  documentLimits,
  postLength,
  safePostLink,
  type InlineSpan,
  type PostBlock,
} from './post-model';

const blockTypes = [
  ['paragraph', 'Paragraph'],
  ['heading', 'Heading'],
  ['quote', 'Quote'],
  ['unorderedList', 'Bulleted list'],
  ['orderedList', 'Numbered list'],
  ['codeBlock', 'Code block'],
] as const;
type BlockType = PostBlock['type'];

function InlineContent({ spans }: { spans: InlineSpan[] }) {
  return spans.map((span, index) => {
    let node: ReactNode = span.text;
    if (span.code) node = <code>{node}</code>;
    if (span.bold) node = <strong>{node}</strong>;
    if (span.italic) node = <em>{node}</em>;
    const url = span.href ? safePostLink(span.href) : undefined;
    return url ? (
      <a key={index} href={url} target="_blank" rel="noopener noreferrer">
        {node}
      </a>
    ) : (
      <span key={index}>{node}</span>
    );
  });
}

export function RichTextRenderer({ content }: { content: PostBlock[] }) {
  return (
    <div className="post-content">
      {content.map((block, index) => {
        switch (block.type) {
          case 'paragraph':
            return (
              <p key={index}>
                <InlineContent spans={block.spans} />
              </p>
            );
          case 'quote':
            return (
              <blockquote key={index}>
                <InlineContent spans={block.spans} />
              </blockquote>
            );
          case 'heading': {
            const Heading = block.level === 2 ? 'h2' : 'h3';
            return (
              <Heading key={index}>
                <InlineContent spans={block.spans} />
              </Heading>
            );
          }
          case 'codeBlock':
            return (
              <pre key={index} tabIndex={0}>
                <code>{block.text}</code>
              </pre>
            );
          case 'orderedList':
          case 'unorderedList': {
            const List = block.type === 'orderedList' ? 'ol' : 'ul';
            return (
              <List key={index}>
                {block.items.map((item, position) => (
                  <li key={position}>
                    <InlineContent spans={item} />
                  </li>
                ))}
              </List>
            );
          }
        }
      })}
    </div>
  );
}

type InlineFormat = 'bold' | 'italic' | 'code';

function SpanField({
  span,
  label,
  replace,
  remove,
  canSplit,
}: {
  span: InlineSpan;
  label: string;
  replace: (spans: InlineSpan[]) => void;
  remove?: () => void;
  canSplit: boolean;
}) {
  const field = useRef<HTMLTextAreaElement>(null);
  const [linkEditor, setLinkEditor] = useState(Boolean(span.href));

  function format(key: InlineFormat) {
    const start = field.current?.selectionStart ?? 0;
    const end = field.current?.selectionEnd ?? 0;
    const toggle = { ...span, [key]: !span[key] };
    if (
      !canSplit ||
      end === start ||
      (start === 0 && end === span.text.length)
    ) {
      replace([toggle]);
      return;
    }
    replace([
      ...(start ? [{ ...span, text: span.text.slice(0, start) }] : []),
      { ...toggle, text: span.text.slice(start, end) },
      ...(end < span.text.length
        ? [{ ...span, text: span.text.slice(end) }]
        : []),
    ]);
  }

  return (
    <div className="post-span">
      <label className="staff-field">
        {label}
        <textarea
          ref={field}
          rows={2}
          value={span.text}
          onChange={(event) =>
            replace([{ ...span, text: event.currentTarget.value }])
          }
        />
      </label>
      <div
        className="button-row"
        role="group"
        aria-label={`Formatting for ${label}`}
      >
        <Button
          className="button-outline"
          aria-pressed={Boolean(span.bold)}
          onClick={() => format('bold')}
        >
          Bold
        </Button>
        <Button
          className="button-outline"
          aria-pressed={Boolean(span.italic)}
          onClick={() => format('italic')}
        >
          Italic
        </Button>
        <Button
          className="button-outline"
          aria-pressed={Boolean(span.code)}
          onClick={() => format('code')}
        >
          Inline code
        </Button>
        <Button
          className="button-outline"
          aria-expanded={linkEditor}
          onClick={() => setLinkEditor(!linkEditor)}
        >
          Link
        </Button>
        {remove && (
          <Button className="button-quiet" onClick={remove}>
            Remove text segment
          </Button>
        )}
      </div>
      {linkEditor && (
        <label className="staff-field">
          HTTPS link for {label}
          <input
            type="url"
            value={span.href ?? ''}
            placeholder="https://example.com"
            maxLength={2048}
            onChange={(event) =>
              replace([
                { ...span, href: event.currentTarget.value || undefined },
              ])
            }
          />
        </label>
      )}
    </div>
  );
}

function SpanFields({
  spans,
  label,
  onChange,
}: {
  spans: InlineSpan[];
  label: string;
  onChange: (spans: InlineSpan[]) => void;
}) {
  const rows = spans.length ? spans : [{ text: '' }];
  return (
    <div className="post-spans">
      {rows.map((span, index) => (
        <SpanField
          key={index}
          span={span}
          label={index === 0 ? label : `${label}, segment ${index + 1}`}
          canSplit={rows.length <= 98}
          replace={(segments) =>
            onChange([
              ...rows.slice(0, index),
              ...segments,
              ...rows.slice(index + 1),
            ])
          }
          remove={
            rows.length > 1
              ? () => onChange(rows.filter((_, position) => position !== index))
              : undefined
          }
        />
      ))}
      <Button
        className="button-outline justify-self-start"
        disabled={rows.length === 100}
        onClick={() => onChange([...rows, { text: '' }])}
      >
        Add text segment
      </Button>
    </div>
  );
}

function newBlock(type: BlockType): PostBlock {
  switch (type) {
    case 'heading':
      return { type, level: 2, spans: [{ text: '' }] };
    case 'orderedList':
    case 'unorderedList':
      return { type, items: [[{ text: '' }]] };
    case 'codeBlock':
      return { type, text: '' };
    default:
      return { type, spans: [{ text: '' }] };
  }
}

function BlockField({
  block,
  label,
  change,
}: {
  block: PostBlock;
  label: string;
  change: (block: PostBlock) => void;
}) {
  if (block.type === 'codeBlock')
    return (
      <label className="staff-field">
        {label}
        <textarea
          className="post-code-input"
          rows={5}
          value={block.text}
          onChange={(event) =>
            change({ ...block, text: event.currentTarget.value })
          }
        />
      </label>
    );
  if ('spans' in block)
    return (
      <>
        {block.type === 'heading' && (
          <label className="staff-field">
            Heading level
            <select
              value={block.level}
              onChange={(event) =>
                change({
                  ...block,
                  level: event.currentTarget.value === '3' ? 3 : 2,
                })
              }
            >
              <option value={2}>Heading 2</option>
              <option value={3}>Heading 3</option>
            </select>
          </label>
        )}
        <SpanFields
          spans={block.spans}
          label={label}
          onChange={(spans) => change({ ...block, spans })}
        />
      </>
    );
  return (
    <>
      {block.items.map((item, index) => (
        <div className="post-list-item" key={index}>
          <SpanFields
            spans={item}
            label={`${label}, item ${index + 1}`}
            onChange={(spans) =>
              change({
                ...block,
                items: block.items.map((current, position) =>
                  position === index ? spans : current,
                ),
              })
            }
          />
          {block.items.length > 1 && (
            <Button
              className="button-quiet"
              onClick={() =>
                change({
                  ...block,
                  items: block.items.filter(
                    (_, position) => position !== index,
                  ),
                })
              }
            >
              Remove list item {index + 1}
            </Button>
          )}
        </div>
      ))}
      <Button
        className="button-outline justify-self-start"
        disabled={block.items.length === 100}
        onClick={() =>
          change({ ...block, items: [...block.items, [{ text: '' }]] })
        }
      >
        Add list item
      </Button>
    </>
  );
}

export function RichTextEditor({
  content,
  onChange,
}: {
  content: PostBlock[];
  onChange: (value: PostBlock[]) => void;
}) {
  const [type, setType] = useState<BlockType>('paragraph');
  const countId = useId();
  const blocks = content.length ? content : [newBlock('paragraph')];
  const count = postLength(content);

  function move(index: number, offset: number) {
    const target = index + offset;
    const from = blocks[index];
    const to = blocks[target];
    if (from && to)
      onChange(
        blocks.map((block, position) =>
          position === index ? to : position === target ? from : block,
        ),
      );
  }

  return (
    <fieldset className="post-editor-fieldset" aria-describedby={countId}>
      <legend>Post content</legend>
      <p className="field-hint">
        Add blocks and use the formatting controls to style selected text.
      </p>
      <p className="field-hint" id={countId}>
        {count.toLocaleString()} / {documentLimits.characters.toLocaleString()}{' '}
        characters
      </p>
      {blocks.map((block, index) => (
        <fieldset className="post-block" key={index}>
          <legend>
            {index + 1}.{' '}
            {blockTypes.find(([value]) => value === block.type)?.[1]}
          </legend>
          <BlockField
            block={block}
            label={`Post content ${index + 1}`}
            change={(replacement) =>
              onChange(
                blocks.map((current, position) =>
                  position === index ? replacement : current,
                ),
              )
            }
          />
          <div
            className="button-row"
            aria-label={`Actions for block ${index + 1}`}
          >
            {blocks.length > 1 && (
              <>
                <Button
                  className="button-quiet"
                  disabled={index === 0}
                  onClick={() => move(index, -1)}
                  aria-label={`Move block ${index + 1} up`}
                >
                  Move up
                </Button>
                <Button
                  className="button-quiet"
                  disabled={index === blocks.length - 1}
                  onClick={() => move(index, 1)}
                  aria-label={`Move block ${index + 1} down`}
                >
                  Move down
                </Button>
              </>
            )}
            <Button
              className="button-quiet"
              onClick={() =>
                onChange(blocks.filter((_, position) => position !== index))
              }
            >
              Remove block {index + 1}
            </Button>
          </div>
        </fieldset>
      ))}
      <div className="post-block-add">
        <label className="staff-field">
          Block type
          <select
            value={type}
            onChange={(event) => {
              const choice = blockTypes.find(
                ([value]) => value === event.currentTarget.value,
              )?.[0];
              if (choice) setType(choice);
            }}
          >
            {blockTypes.map(([value, name]) => (
              <option value={value} key={value}>
                {name}
              </option>
            ))}
          </select>
        </label>
        <Button
          className="button-outline"
          disabled={blocks.length >= documentLimits.blocks}
          onClick={() => onChange([...blocks, newBlock(type)])}
        >
          Add block
        </Button>
      </div>
    </fieldset>
  );
}
