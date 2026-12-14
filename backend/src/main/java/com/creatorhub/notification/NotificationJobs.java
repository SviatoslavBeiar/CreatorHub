package com.creatorhub.notification;

import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

import static com.creatorhub.notification.NotificationModels.*;

@Component
public class NotificationJobs {
    private static final Logger LOG = LoggerFactory.getLogger(NotificationJobs.class);
    private final NotificationStore store;
    private final NotificationRecipients recipients;
    private final NotificationEmail mail;
    private final TransactionTemplate transactions;
    private final boolean enabled;
    private final int batchSize;
    private final int fanoutSize;
    private final int emailBatchSize;
    private final int maxAttempts;
    private final int retentionDays;

    NotificationJobs(NotificationStore store, NotificationRecipients recipients, NotificationEmail mail,
                     PlatformTransactionManager transactions,
                     @Value("${creatorhub.notifications.enabled:true}") boolean enabled,
                     @Value("${creatorhub.notifications.batch-size:20}") int batchSize,
                     @Value("${creatorhub.notifications.fanout-size:40}") int fanoutSize,
                     @Value("${creatorhub.notifications.email-batch-size:5}") int emailBatchSize,
                     @Value("${creatorhub.notifications.max-attempts:6}") int maxAttempts,
                     @Value("${creatorhub.notifications.retention-days:90}") int retentionDays) {
        if (batchSize < 1 || batchSize > 100 || fanoutSize < 1 || fanoutSize > 100 || emailBatchSize < 1
                || emailBatchSize > 10 || maxAttempts < 1 || maxAttempts > 10 || retentionDays < 1 || retentionDays > 365) {
            throw new IllegalArgumentException("Invalid notification worker limits.");
        }
        this.store = store;
        this.recipients = recipients;
        this.mail = mail;
        this.transactions = new TransactionTemplate(transactions);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.enabled = enabled;
        this.batchSize = batchSize;
        this.fanoutSize = fanoutSize;
        this.emailBatchSize = emailBatchSize;
        this.maxAttempts = maxAttempts;
        this.retentionDays = retentionDays;
    }

    @Scheduled(initialDelayString = "${creatorhub.notifications.interval:5s}",
            fixedDelayString = "${creatorhub.notifications.interval:5s}")
    void processOutbox() {
        if (enabled) runOutboxBatch();
    }

    @Scheduled(initialDelayString = "${creatorhub.notifications.email-interval:15s}",
            fixedDelayString = "${creatorhub.notifications.email-interval:15s}")
    void processEmail() {
        if (enabled) runDeliveryBatch();
    }

    @Scheduled(initialDelayString = "1h", fixedDelayString = "1h")
    void retention() {
        if (enabled) store.cleanup(retentionDays);
    }

    public int runOutboxBatch() {
        int processed = 0;
        while (processed < batchSize) {
            var claim = claim(false);
            if (claim == null) break;
            try {
                transactions.executeWithoutResult(status -> store.event(claim).ifPresent(event -> apply(claim, event)));
            } catch (RuntimeException error) {
                fail(false, claim, "processing_failed", error);
            }
            processed++;
        }
        return processed;
    }

    public int runDeliveryBatch() {
        int processed = 0;
        while (processed < emailBatchSize) {
            var claim = claim(true);
            if (claim == null) break;
            try {
                send(claim);
            } catch (MessagingException | MailException error) {
                fail(true, claim, "smtp_failed", error);
            } catch (RuntimeException error) {
                fail(true, claim, "delivery_failed", error);
            }
            processed++;
        }
        return processed;
    }

    private Claim claim(boolean email) {
        return transactions.execute(status -> store.claim(email).orElse(null));
    }

    private void apply(Claim claim, Event event) {
        if (claim.attempts() > maxAttempts) {
            store.complete(false, claim, "FAILED", "attempt_limit");
            return;
        }
        Kind kind = parse(event);
        if (kind == null) {
            store.complete(false, claim, "FAILED", "unsupported_event");
            return;
        }
        if (kind == Kind.POST_PUBLISHED) {
            var creator = recipients.publicationCreator(event.resource());
            if (creator.isPresent()) {
                var candidates = recipients.publicationCandidates(event, fanoutSize);
                for (var candidate : candidates) {
                    UUID user = candidate.recipient();
                    if (eligible(event, kind, user) && recipients.publicationEligible(event, candidate, creator.orElseThrow())) {
                        emit(event, kind, user);
                    }
                }
                if (candidates.size() == fanoutSize) {
                    store.advance(claim, candidates.getLast().recipient());
                    return;
                }
            }
        } else if (kind == Kind.REPORT_RESOLVED || kind == Kind.REPORT_DISMISSED) {
            var reporters = recipients.reportRecipients(event, fanoutSize);
            for (UUID reporter : reporters) {
                if (eligible(event, kind, reporter)) emit(event, kind, reporter);
            }
            if (reporters.size() == fanoutSize) {
                store.advance(claim, reporters.getLast());
                return;
            }
        } else {
            recipients.direct(event, kind).filter(user -> eligible(event, kind, user)).ifPresent(user -> emit(event, kind, user));
        }
        store.complete(false, claim, "COMPLETED", null);
    }

    private boolean eligible(Event event, Kind kind, UUID recipient) {
        return !Objects.equals(event.actor(), recipient) && recipients.eligible(recipient, kind);
    }

    private void emit(Event event, Kind kind, UUID recipient) {
        store.create(recipient, event, kind, store.enabled(recipient, kind, Channel.IN_APP),
                supportsEmail(kind) && store.enabled(recipient, kind, Channel.EMAIL));
    }

    private void send(Claim claim) throws MessagingException {
        if (claim.attempts() > maxAttempts) {
            store.complete(true, claim, "FAILED", "attempt_limit");
            return;
        }
        var delivery = store.delivery(claim).orElse(null);
        if (delivery == null) return;
        Kind kind = parse(delivery.event());
        if (kind == null || !supportsEmail(kind)) {
            store.complete(true, claim, "FAILED", "unsupported_event");
            return;
        }
        var address = recipients.email(delivery.recipient());
        if (address.isEmpty() || !store.enabled(delivery.recipient(), kind, Channel.EMAIL)) {
            store.complete(true, claim, "SKIPPED", "recipient_unavailable");
            return;
        }
        // The claim is committed before SMTP. If SMTP's outcome is ambiguous the same request may be resent.
        mail.send(address.get(), kind);
        store.complete(true, claim, "SENT", null);
    }

    private void fail(boolean email, Claim claim, String code, Exception error) {
        LOG.warn("Notification processing failed (email={}, attempt={}, type={})", email, claim.attempts(), error.getClass().getSimpleName());
        if (claim.attempts() >= maxAttempts) store.complete(email, claim, "FAILED", code);
        else store.retry(email, claim, code, Duration.ofSeconds(15L << (claim.attempts() - 1)));
    }

    private static Kind parse(Event event) {
        if (event.version() != 1) return null;
        try {
            return event.kind();
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
