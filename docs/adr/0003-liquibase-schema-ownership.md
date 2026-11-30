# ADR 0003. Liquibase owns the schema

**Status** Accepted

Apply versioned Liquibase migrations to PostgreSQL and configure Hibernate to validate entity mappings at startup. Run a PostgreSQL Testcontainer in CI to verify schema initialization with the real database engine. Each schema change requires a migration, and deployment must arrange migration permissions and sequencing.
