import { useEffect, useId, useRef, useState } from 'react';
import { Link, useLocation } from 'react-router';

import { FeedbackMessage } from '@/components/feedback-message';
import { NotificationList, NotificationQueryState } from './notification-list';
import {
  useNotificationCount,
  useNotificationWrites,
  useNotifications,
} from './notification-queries';

const recent = { page: 0, size: 5, unread: false };

export function NotificationBell() {
  const { key } = useLocation();
  const [openAt, setOpenAt] = useState<string>();
  const open = openAt === key;
  const button = useRef<HTMLButtonElement>(null);
  const control = useRef<HTMLDivElement>(null);
  const id = useId();
  const count = useNotificationCount();
  const notifications = useNotifications(recent, open);
  const writes = useNotificationWrites();

  useEffect(() => {
    if (!open) return;
    function dismiss(event: PointerEvent) {
      if (
        event.target instanceof Node &&
        !control.current?.contains(event.target)
      )
        setOpenAt(undefined);
    }
    document.addEventListener('pointerdown', dismiss);
    return () => document.removeEventListener('pointerdown', dismiss);
  }, [open]);

  const unread = count.data ?? 0;
  const close = () => setOpenAt(undefined);
  return (
    <div
      className="notification-control"
      ref={control}
      onKeyDown={(event) => {
        if (event.key === 'Escape' && open) {
          event.stopPropagation();
          close();
          button.current?.focus();
        }
      }}
    >
      <button
        type="button"
        ref={button}
        className="button button-quiet notification-bell"
        aria-label="Notifications"
        aria-expanded={open}
        aria-controls={open ? id : undefined}
        aria-describedby={`${id}-unread`}
        onClick={() => setOpenAt(open ? undefined : key)}
      >
        <span className="notification-bell-icon" aria-hidden="true">
          🔔
        </span>
        {unread > 0 && (
          <span className="notification-badge" aria-hidden="true">
            {unread > 99 ? '99+' : unread}
          </span>
        )}
      </button>
      <span className="sr-only" id={`${id}-unread`}>
        {count.isSuccess ? `${unread} unread` : 'Unread count unavailable'}
      </span>
      {open && (
        <section
          className="notification-popover"
          id={id}
          aria-label="Recent notifications"
        >
          <h2>Recent notifications</h2>
          {writes.error && (
            <FeedbackMessage error>{writes.error}</FeedbackMessage>
          )}
          <NotificationQueryState
            query={notifications}
            loading="Loading recent notifications…"
          >
            {({ items }) =>
              items.length ? (
                <NotificationList
                  items={items}
                  busy={writes.disabled}
                  changeRead={(action) => void writes.run(action)}
                  onOpen={close}
                  showUnreadAction={false}
                />
              ) : (
                <p className="muted">You have no notifications yet.</p>
              )
            }
          </NotificationQueryState>
          <Link className="text-link" to="/notifications" onClick={close}>
            View all notifications
          </Link>
        </section>
      )}
    </div>
  );
}
