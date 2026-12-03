# ADR 0011. Structured posts and audience access

Status: accepted.

Store one bounded JSONB document of supported block and inline types. The editor and renderer share the same structure, so text formatting needs no raw HTML. The API validates the structure even when the editor is bypassed.

Require current parent eligibility and post publication on external reads. Check persisted follows for follower-only access and explicitly deny paid viewer access. Use separately shaped locked and full responses. Carry only summaries in the timelines and feed. The future entitlement resolver can supply a paid decision at the audience boundary, and future attachments can use the same policy.

Use the creator owner account lock to order post writes against membership changes and restrictions. Require an observed post version to detect stale edits. Keep slug and first publication timestamp after first publication and retain archived rows and tier links. [Post contract](../post-contract.md)
