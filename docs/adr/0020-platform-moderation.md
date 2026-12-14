# 0020. Platform moderation and creator visibility

Phase 16 adds private user reports and staff decisions while preserving account administration, creator publication, creator comment moderation and subscription entitlements.

Store separate reports, cases and action history. Coalesce unresolved cases for the same stable target and allow one submission per reporter in each case. Keep the target's immutable identity rather than copying the content into staff records. Case review supplies report metadata and does not widen access to protected content. Appending the audit and outbox evidence in the decision transaction keeps the visible decision and its history consistent.

Use independent platform visibility flags on creators, posts and comments. Apply them to existing public and audience projections so public feeds, discovery, saved posts, discussions, notification targets and attachment authorization use the same decisions. Creator publishing operations retain their original semantics. A staff restoration clears the platform flag and preserves any separate publication or access limitation.

The existing outbox dispatches durable report outcomes in bounded recipient batches. Owner messages contain generic visibility information. Platform-level financial summaries reuse the existing evidence classification and currency boundaries and add no financial write path.
