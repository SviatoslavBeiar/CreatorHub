# ADR 0007. Account administration and audit history

Status: accepted.

## Context

Staff need to administer roles and restrict eligible accounts. Existing accounts have live database authorization and server-side refresh sessions. Two staff writes can otherwise affect the same privilege or leave the deployment without a usable administrator.

## Decision

Require current roles and active sessions at authorization time. Admin and moderator commands serialize using a transaction advisory lock, then acquire and check the actor and target account rows. Existing authentication operations hold only their account row lock. Successful privilege changes revoke target sessions and commit with an audit record. Request identity comes from the signed session subject. Account-specific endpoints still enforce ownership.

Allow only operator-invoked, non-web initialization of the first administrator. Both role assignments and the unique bootstrap audit event guard the command. Persist a timestamp for temporary suspensions and use it at authentication time so enforcement follows the clock without a scheduler. Persist supporting restriction history separately and retain it across restore and expiration.

## Consequences

Staff writes are infrequent and globally serialized. Read paths can complete while a staff transaction is in flight, as with other database-backed authorization. Every subsequent request observes committed role, status and session state. The same-origin CSRF cookie covers the additional API endpoints. Refresh tokens retain their narrower path.

Audit records are append-only through the application and database retention uses restrictive foreign keys. A separate tamper-evident store, privileged recovery automation and retention tooling remain future operational work. [Authorization contract](../authorization-contract.md)
