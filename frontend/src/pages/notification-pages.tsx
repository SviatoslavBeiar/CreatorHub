import { useState, type FormEvent } from 'react';
import { Link } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { CreatorPagination } from '@/features/creator/creator-ui';
import {
  categoryLabels,
  isNotificationCategory,
  notificationKinds,
  type NotificationCategory,
  type NotificationPreference,
} from '@/features/notifications/notification-api';
import {
  NotificationList,
  NotificationQueryState,
} from '@/features/notifications/notification-list';
import {
  useNotificationCount,
  useNotificationPreferences,
  useNotificationWrites,
  useNotifications,
} from '@/features/notifications/notification-queries';

const categories = Object.keys(categoryLabels).filter(isNotificationCategory);

export function NotificationCenterPage() {
  const [page, setPage] = useState(0);
  const [unread, setUnread] = useState(false);
  const [category, setCategory] = useState<NotificationCategory>();
  const query = useNotifications({ page, size: 20, unread, category });
  const count = useNotificationCount();
  const writes = useNotificationWrites();

  return (
    <div className="page-stack profile-page">
      <header className="page-heading">
        <h1>Notifications</h1>
        <p>Keep up with your community, memberships, and account.</p>
      </header>
      <div className="notification-filter surface">
        <label className="staff-field">
          <span>Category</span>
          <select
            value={category ?? ''}
            onChange={(event) => {
              const value = event.currentTarget.value;
              setCategory(isNotificationCategory(value) ? value : undefined);
              setPage(0);
            }}
          >
            <option value="">All categories</option>
            {categories.map((name) => (
              <option key={name} value={name}>
                {categoryLabels[name]}
              </option>
            ))}
          </select>
        </label>
        <label className="notification-checkbox">
          <input
            type="checkbox"
            checked={unread}
            onChange={(event) => {
              setUnread(event.currentTarget.checked);
              setPage(0);
            }}
          />
          Unread only
        </label>
        <div className="button-row">
          <Button
            className="button-outline"
            disabled={writes.disabled || count.data === 0}
            onClick={() => void writes.run({ kind: 'all' })}
          >
            Mark all as read
          </Button>
          <Link className="text-link" to="/settings/notifications">
            Notification settings
          </Link>
        </div>
      </div>
      {writes.error && <FeedbackMessage error>{writes.error}</FeedbackMessage>}
      <NotificationQueryState query={query} loading="Loading notifications…">
        {(result) => (
          <section
            className="surface notification-timeline"
            aria-label="Notification timeline"
          >
            {result.items.length ? (
              <NotificationList
                items={result.items}
                busy={writes.disabled}
                changeRead={(action) => void writes.run(action)}
              />
            ) : (
              <div className="notification-empty">
                <p className="muted">
                  {unread
                    ? 'No unread notifications.'
                    : category
                      ? 'No notifications in this category.'
                      : 'You have no notifications yet.'}
                </p>
                {(unread || category) && (
                  <Button
                    className="button-outline"
                    onClick={() => {
                      setUnread(false);
                      setCategory(undefined);
                      setPage(0);
                    }}
                  >
                    Clear filters
                  </Button>
                )}
              </div>
            )}
            <CreatorPagination
              {...result}
              label="Notification pages"
              update={setPage}
            />
          </section>
        )}
      </NotificationQueryState>
    </div>
  );
}

const channelLabels = { IN_APP: 'In-app', EMAIL: 'Email' } as const;
const preferenceId = ({ kind, channel }: NotificationPreference) =>
  `${kind}:${channel}`;

export function NotificationSettingsPage() {
  const query = useNotificationPreferences();
  const writes = useNotificationWrites();
  const [draft, setDraft] = useState<Record<string, boolean>>({});
  const [saved, setSaved] = useState(false);
  const changes = (query.data ?? []).flatMap((preference) => {
    const enabled = draft[preferenceId(preference)];
    return enabled !== undefined && enabled !== preference.enabled
      ? [{ ...preference, enabled }]
      : [];
  });

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!changes.length) return;
    setSaved(false);
    if (await writes.run({ kind: 'preferences', changes })) {
      setDraft({});
      setSaved(true);
    }
  }

  return (
    <div className="page-stack profile-page">
      <header className="page-heading">
        <h1>Notification settings</h1>
        <p>
          Choose which optional updates reach your inbox or email. Account
          verification and recovery emails always remain available.
        </p>
        <Link className="text-link" to="/notifications">
          View notifications
        </Link>
      </header>
      <NotificationQueryState
        query={query}
        loading="Loading notification settings…"
      >
        {(preferences) => (
          <form
            className="notification-preferences"
            onSubmit={(event) => void submit(event)}
          >
            {categories.map((category) => {
              const rows = preferences.filter(
                (preference) =>
                  notificationKinds[preference.kind][0] === category,
              );
              const kinds = [
                ...new Set(rows.map((preference) => preference.kind)),
              ];
              return kinds.length ? (
                <fieldset
                  key={category}
                  className="surface notification-preference-group"
                  disabled={writes.disabled}
                >
                  <legend>{categoryLabels[category]}</legend>
                  {kinds.map((kind) => (
                    <div className="notification-preference-row" key={kind}>
                      <strong>{notificationKinds[kind][1]}</strong>
                      <div className="notification-channels">
                        {rows
                          .filter((preference) => preference.kind === kind)
                          .map((preference) => {
                            const id = preferenceId(preference);
                            const channel = channelLabels[preference.channel];
                            return (
                              <label className="notification-checkbox" key={id}>
                                <input
                                  type="checkbox"
                                  aria-label={`${notificationKinds[kind][1]} ${channel}`}
                                  checked={draft[id] ?? preference.enabled}
                                  onChange={(event) => {
                                    const enabled = event.currentTarget.checked;
                                    setDraft((current) => ({
                                      ...current,
                                      [id]: enabled,
                                    }));
                                    setSaved(false);
                                  }}
                                />
                                {channel}
                              </label>
                            );
                          })}
                      </div>
                    </div>
                  ))}
                </fieldset>
              ) : null;
            })}
            {!preferences.length && (
              <p className="muted">There are no configurable preferences.</p>
            )}
            {writes.error && (
              <FeedbackMessage error>{writes.error}</FeedbackMessage>
            )}
            {saved && (
              <FeedbackMessage>Notification preferences saved.</FeedbackMessage>
            )}
            <div className="button-row">
              <Button
                type="submit"
                className="button-primary"
                disabled={writes.disabled || !changes.length}
              >
                Save preferences
              </Button>
            </div>
          </form>
        )}
      </NotificationQueryState>
    </div>
  );
}
