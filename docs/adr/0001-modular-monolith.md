# ADR 0001. Modular monolith

**Status** Accepted

CreatorHub needs clear domain ownership and consistent transactions while product boundaries evolve. Run a single backend application and PostgreSQL database, and organize code by business feature. Modules communicate through narrow application interfaces and own their writes. This keeps deployment and transaction handling simple. Dependencies and table ownership require architectural review as modules gain code.
