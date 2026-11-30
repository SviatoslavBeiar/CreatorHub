# Database

CreatorHub uses PostgreSQL 18. Compose mounts the `postgres-data` named volume at `/var/lib/postgresql`, the PostgreSQL 18 image's volume root. Local clients can connect to the published loopback port. The backend uses the internal Compose hostname `postgres`. [PostgreSQL official image](https://hub.docker.com/_/postgres)

Liquibase bootstraps schema history and records the foundation baseline in `databasechangelog` and `databasechangeloglock`. Business tables arrive alongside their owning features. Hibernate uses `ddl-auto=validate`, and Open Session in View is disabled.

## Migrations and data modeling

- Add unique, ordered change sets to the changelog. Treat published changes as immutable and use forward migrations for corrections.
- Use Java `UUID` with PostgreSQL `uuid` for application IDs. Keep provider-assigned identifiers in separate columns with uniqueness scoped to the provider account when necessary.
- Store instants in `timestamptz`. Record monetary values as integer minor units with their currency. Add foreign keys where they protect integrity, with deletion and retention behavior defined by the owning modules.
- Keep schema changes compatible with overlapping releases when deployments require them. Test migrations on a clean database and representative prior data once business tables exist.
- Use verified backups and restore procedures in deployed environments. The Compose bootstrap role is suitable for local development. Before production, provision a restricted application role and a separate migration role.

The PostgreSQL integration test exercises migrations against the same database major version used by Compose.
