# CreatorHub repository guidance

CreatorHub is a Java and TypeScript monorepo. Keep shared infrastructure and cross-module design records at the root. Follow the nearest `AGENTS.md` when working in `backend/` or `frontend/`.

- Implement business features within their owning modules. Record shared contracts and ownership in `docs/architecture.md` and document architectural decisions in `docs/adr/`.
- Keep real credentials in environment variables or a secret manager. Commit only templates. Avoid embedding credentials in URLs, test logs, image layers, or browser bundles.
- Use stable dependencies. Update the Maven configuration or npm lockfile with the code that needs the change.
- Keep `docs/openapi.yaml` in sync with exposed APIs and update setup instructions when environment requirements change.
- Run `sh ./mvnw verify` from `backend/` and `npm run typecheck`, `npm run lint`, and `npm run build` from `frontend/` for changes affecting either side of the API. A Docker engine is required for the PostgreSQL integration test.
- Validate Compose changes with `docker compose config --quiet` and verify public API calls through the frontend origin.

### Git Workflow

- One phase = one feature branch (`feature/phase-XX-short-name`) and one pull request.
- Before starting a phase, verify Git status, synchronize with the approved main baseline and confirm previous phase integration.
- Before implementation, list the planned logical commits.
- Commit after each completed and independently verified logical step.
- Each commit must build and pass relevant tests.
- Keep tests in the same commit as the functionality they cover.
- Use Conventional Commits.
- Keep commits focused, atomic and independently reviewable.
- Do not mix unrelated changes, speculative refactoring or formatting changes into feature commits.
- Review the staged diff and check for credentials and unintended artifacts before every commit.
- Never commit credentials, private runtime data, secret environment files, generated build artifacts or raw local benchmark outputs.
- Update PLANS.md after every completed milestone with actual verification results, commit references, remaining tasks and the exact next step.
- When resuming interrupted sessions, inspect existing commits, working-tree changes and checkpoints before continuing.
- Do not duplicate completed work.
- Local commits are permitted during implementation unless explicitly prohibited by the current task.
- Do not push, create or update pull requests, merge, squash, rebase, force-push or rewrite Git history without explicit user approval.
- Never discard existing user changes without explicit approval.
- Before requesting final integration approval, report commit history, test results, working-tree status and remaining limitations.

The incremental commit workflow takes effect with the next development phase. Earlier commits retain their original history.
