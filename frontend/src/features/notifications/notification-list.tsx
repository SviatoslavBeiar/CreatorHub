import type { UseQueryResult } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  categoryLabels,
  type NotificationItem,
  type NotificationReadAction,
} from './notification-api';
import { notificationError, retryUntil } from './notification-queries';

const displayTime = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});

export function NotificationQueryState<T>({
  query,
  loading,
  children,
}: {
  query: UseQueryResult<T, unknown>;
  loading: string;
  children: (data: T) => ReactNode;
}) {
  if (query.isError) {
    const waitsForServer = retryUntil(query.error, query.errorUpdatedAt) > 0;
    return (
      <div className="notification-feedback">
        <FeedbackMessage error>
          {notificationError(query.error)}
        </FeedbackMessage>
        <Button
          className="button-outline"
          onClick={() => void query.refetch()}
          disabled={waitsForServer || query.isFetching}
        >
          Try again
        </Button>
      </div>
    );
  }
  if (!query.isSuccess)
    return (
      <p className="muted" role="status">
        {loading}
      </p>
    );
  return children(query.data);
}

export function NotificationList({
  items,
  changeRead,
  busy,
  onOpen,
  showUnreadAction = true,
}: {
  items: NotificationItem[];
  changeRead: (action: NotificationReadAction) => void;
  busy: boolean;
  onOpen?: () => void;
  showUnreadAction?: boolean;
}) {
  return (
    <ul className="notification-list">
      {items.map((item) => (
        <li
          key={item.id}
          className="notification-item"
          data-unread={item.readAt === null}
        >
          <div className="notification-meta">
            <span className="badge">{categoryLabels[item.category]}</span>
            {item.readAt === null && (
              <span className="notification-unread">Unread</span>
            )}
            <time className="muted" dateTime={item.createdAt}>
              {displayTime.format(new Date(item.createdAt))}
            </time>
          </div>
          <p>{item.message}</p>
          <div className="button-row">
            {item.targetPath ? (
              <Link className="text-link" onClick={onOpen} to={item.targetPath}>
                Open
              </Link>
            ) : item.kind === 'PLATFORM_CONTENT_HIDDEN' ||
              item.kind === 'PLATFORM_CONTENT_RESTORED' ? null : (
              <span className="muted">Resource unavailable</span>
            )}
            {(item.readAt === null || showUnreadAction) && (
              <Button
                className="button-outline"
                disabled={busy}
                onClick={() =>
                  changeRead({
                    id: item.id,
                    kind: item.readAt === null ? 'read' : 'unread',
                  })
                }
              >
                {item.readAt === null ? 'Mark as read' : 'Mark as unread'}
              </Button>
            )}
          </div>
        </li>
      ))}
    </ul>
  );
}
