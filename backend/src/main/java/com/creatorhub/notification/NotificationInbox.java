package com.creatorhub.notification;

import com.creatorhub.post.PostEngagement;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static com.creatorhub.notification.NotificationModels.*;

@Service
class NotificationInbox {
    private final NotificationStore store;
    private final NotificationRecipients recipients;
    private final PostEngagement access;

    NotificationInbox(NotificationStore store, NotificationRecipients recipients, PostEngagement access) {
        this.store = store;
        this.recipients = recipients;
        this.access = access;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page list(Jwt jwt, int page, int size, boolean unread, Category category) {
        if (page < 0 || size < 1 || size > 50) throw invalid("Use a nonnegative page and a page size from 1 to 50.");
        UUID user = access.requireEngagementViewer(jwt);
        var rows = store.list(user, page, size, unread, category);
        return new Page(recipients.render(user, rows), page, size, store.count(user, unread, category));
    }

    @Transactional(readOnly = true)
    public Unread unread(Jwt jwt) {
        return new Unread(store.count(access.requireEngagementViewer(jwt), true, null));
    }

    @Transactional
    public void read(Jwt jwt, UUID id, boolean read) {
        store.setRead(access.requireEngagementViewer(jwt), id, read);
    }

    @Transactional
    public void readAll(Jwt jwt) {
        store.readAll(access.requireEngagementViewer(jwt));
    }

    @Transactional(readOnly = true)
    public List<Preference> preferences(Jwt jwt) {
        return preferences(access.requireEngagementViewer(jwt));
    }

    @Transactional
    public List<Preference> patchPreferences(Jwt jwt, List<Preference> preferences) {
        UUID user = access.requireEngagementViewer(jwt);
        var seen = new HashSet<Key>();
        for (Preference preference : preferences) {
            if (preference.channel() == Channel.EMAIL && !supportsEmail(preference.kind())) {
                throw invalid("Email delivery is unavailable for this notification type.");
            }
            if (!seen.add(new Key(preference.kind(), preference.channel()))) {
                throw invalid("Provide each notification preference once.");
            }
        }
        // A common lock order makes differently ordered overlapping preference patches safe.
        preferences.stream().sorted(java.util.Comparator.comparing(Preference::kind).thenComparing(Preference::channel))
                .forEach(preference -> store.preference(user, preference));
        return preferences(user);
    }

    private List<Preference> preferences(UUID user) {
        var saved = new HashMap<Key, Boolean>();
        for (Preference preference : store.preferences(user)) {
            saved.put(new Key(preference.kind(), preference.channel()), preference.enabled());
        }
        var result = new ArrayList<Preference>();
        for (Kind kind : Kind.values()) {
            result.add(new Preference(kind, Channel.IN_APP, saved.getOrDefault(new Key(kind, Channel.IN_APP), true)));
            if (supportsEmail(kind)) result.add(new Preference(kind, Channel.EMAIL, saved.getOrDefault(new Key(kind, Channel.EMAIL), false)));
        }
        return List.copyOf(result);
    }

    private record Key(Kind kind, Channel channel) {}
}
