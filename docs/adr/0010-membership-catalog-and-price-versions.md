# ADR 0010. Membership catalog and immutable price versions

Status: accepted.

Store catalog data separately from creator identity. Membership uses the creator's existing authorization boundary and transactional owner-account lock. It resolves public creator and offer visibility under one database snapshot. Public eligibility does not change the stored tier lifecycle.

Keep stable tier and price UUIDs. A price replacement retires the old offer and inserts a new immutable version in one transaction. Explicit expected-current IDs protect against stale price edits. PostgreSQL enforces creator currency, version uniqueness, one current offer per interval and a current offer for published tiers. A single currency per creator avoids conversion rules while retaining the data needed for future currency-specific offers.

Represent amount in minor units. Publish for informational display while billing readiness remains a separate future decision. Keep benefits as ordered plain text. Withdrawals preserve first publication history and archives preserve retired price versions. [Membership contract](../membership-contract.md)
