# CreatorHub repository guidance

CreatorHub is a Java and TypeScript monorepo. Keep shared infrastructure and cross-module design records at the root. Follow the nearest `AGENTS.md` when working in `backend/` or `frontend/`.

- Implement business features within their owning modules. Record shared contracts and ownership in `docs/architecture.md` and document architectural decisions in `docs/adr/`.
- Keep real credentials in environment variables or a secret manager. Commit only templates. Avoid embedding credentials in URLs, test logs, image layers, or browser bundles.
- Use stable dependencies. Update the Maven configuration or npm lockfile with the code that needs the change.
- Keep `docs/openapi.yaml` in sync with exposed APIs and update setup instructions when environment requirements change.
- Run `sh ./mvnw verify` from `backend/` and `npm run typecheck`, `npm run lint`, and `npm run build` from `frontend/` for changes affecting either side of the API. A Docker engine is required for the PostgreSQL integration test.
- Validate Compose changes with `docker compose config --quiet` and verify public API calls through the frontend origin.
