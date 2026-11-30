# ADR 0004. Account identity and explicit role grants

**Status** Accepted

An account belongs to a person who can have both creator and member activity. Persist one account with independently granted global roles. Seed `USER`, `CREATOR`, `MODERATOR`, and `ADMIN` as role definitions, and represent grants in a unique account-role association. Account creation requires a `USER` grant. A role grant does not imply creator ownership, monetization eligibility, or access to a subscription.

Use PostgreSQL expression indexes for case-insensitive lookup and uniqueness. Declare identifier collations so behavior is independent of the database default. Keep the entered display form and use the same lowercase function during lookup. Broader mailbox normalization and delivery policy remain Phase 02 decisions.

Keep authentication token digests in tables owned by `auth`. Store account hash and status in `user`, allowing account initialization to be one transaction. When credentials change, the calling workflow must also invalidate affected token records.
