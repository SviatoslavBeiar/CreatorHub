package com.creatorhub.moderation;

import java.time.Instant;
import java.util.UUID;

import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import org.springframework.stereotype.Component;

@Component
class ModerationNotices {
    private final DomainOutbox outbox;

    ModerationNotices(DomainOutbox outbox) {
        this.outbox = outbox;
    }

    void closed(UUID caseId, boolean dismissed, Instant now) {
        outbox.append(dismissed ? Kind.REPORT_DISMISSED : Kind.REPORT_RESOLVED,
                caseId, null, null, null, caseId.toString(), now);
    }

    void visibility(UUID caseId, UUID ownerId, boolean hidden, Instant now) {
        outbox.append(hidden ? Kind.PLATFORM_CONTENT_HIDDEN : Kind.PLATFORM_CONTENT_RESTORED,
                caseId, null, null, ownerId, caseId.toString(), now);
    }
}
