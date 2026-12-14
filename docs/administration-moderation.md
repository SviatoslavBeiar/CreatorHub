# Administration and moderation

Signed-in users can report a readable user profile, published creator storefront, fully accessible published post, or visible comment or reply. Reports use a structured category and an optional plain-text explanation of up to 1,000 characters. User reports accept the public username and resolve the stable account ID internally. Locked teasers do not grant eligibility to report the protected post or its discussion. Target lookups use the public profile and creator predicates and the current post audience decision. Staff receive a target reference and report text. Case review does not grant access to private bodies, attachments or media.

Each user can submit one report per unresolved case for a target. Reports about the same target join an open case. Private report history shows only that user's report, its status and a generic outcome. A report never changes visibility by itself. Staff must give a reason of 10–500 characters when resolving, dismissing or restoring content.

| Operation | Active member or creator | Moderator | Administrator |
| --- | --- | --- | --- |
| Submit and view reports | Own reports | Own reports | Own reports |
| Review and claim cases | | Permitted targets, claim for self | Permitted targets, assign staff |
| Resolve or dismiss cases | | Permitted targets | Permitted targets |
| Hide or restore posts and comments | | Permitted targets | Permitted targets |
| Restrict or restore storefront visibility | | | Permitted targets |
| Operational and financial overview | | | Read only |

Moderator case access excludes staff targets and direct account reports about creators. Staff cannot review cases about their own resources. Existing account restrictions, staff self-administration rules and last-administrator protections remain in the account administration workflow. Staff actions serialize on the case row and require current authorization. Assignment starts review. Resolution and dismissal close the case. Restoration records a follow-up action for a restriction made by the case.

Platform visibility is independent of creator publication and comment moderation. Restoring a platform restriction clears only its flag. Drafts, unpublished posts, creator-hidden comments and audiences keep their existing rules. The same visibility decisions protect public discovery, following feeds, saved posts, discussions, notification links and post attachment delivery. Owner Studio editing retains its usual ownership requirements.

The transactional outbox sends generic private report outcomes to reporters and content visibility updates to the affected owner. Reporter notifications link to private report history. Owner updates carry no reporter identity, staff notes or content. Audit events record the actor, case and relevant state changes without duplicating report text or private evidence.

The admin overview uses effective account status, currently public creators and posts, qualifying paid memberships and current open and in-review case counts. Recently resolved cases count resolutions over the preceding 30 days. Financial reports group verified ordinary collections by payment date and currency. They exclude Test Clock evidence. Gross less recorded platform fees describes collections after those fees. Unavailable fee or membership evidence is shown explicitly. These read-only reports use persisted records and preserve existing billing, subscription and entitlement behavior.
