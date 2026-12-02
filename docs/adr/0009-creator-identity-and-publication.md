# ADR 0009. Creator identity and publication

Status: accepted.

Use the existing account as the creator owner. Give the creator an independent UUID, slug, display profile, categories, links and current media. This allows a private personal profile and a published creator page to coexist. A public identity stays stable after its first publication.

Commit draft creation, rules acceptance, the CREATOR role grant and the onboarding audit record together. Existing live authority checks apply the new role and preserve the session. Staff authority remains separate. Published pages and current media require an eligible owner on each request. Withdrawal and temporary account restrictions preserve data and follow records.

Compute eligible follower counts from persisted free follows. Membership tiers and future payment records reference the creator UUID. Publishing, withdrawal and deactivation policies will need to account for subscriber obligations when those workflows exist. [Creator contract](../creator-contract.md)
