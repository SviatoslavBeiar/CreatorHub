# CreatorHub

CreatorHub is the foundation for a creator membership platform. The React app displays the status of a Java 25 and Spring Boot 4.2 API. PostgreSQL 18 and Liquibase provide persistence for accounts, roles, profiles, and future authentication tokens.

## Start with Docker Compose

Prerequisites are Docker with its engine running and the Compose v2 plugin.

1. Copy `.env.example` to `.env` and fill in `POSTGRES_PASSWORD` with a local password.
2. Run `docker compose up --build --wait` from the repository root.
3. Open [CreatorHub](http://localhost:3000). The page calls `/api/health` through its own origin and displays the result.

```sh
curl --fail http://localhost:3000/api/health
# {"status":"UP"}
```

The default host ports bind to loopback. Change `FRONTEND_PORT`, `BACKEND_PORT`, or `POSTGRES_PORT` in `.env` when needed. Run `docker compose down` to stop the stack. The PostgreSQL named volume persists across restarts. The database initialization credentials apply when the volume is created. If you change the password after initialization, update the PostgreSQL role as well.

## Develop locally

Prerequisites are a Java 25 JDK, Node.js 26 with npm, and a Docker engine for PostgreSQL and Testcontainers. The backend's Maven Wrapper downloads Maven on first use. On Linux and macOS, install `unzip` so the wrapper can extract the checksummed distribution.

1. Complete the `.env` setup above and run `docker compose up -d --wait postgres`. If the full Compose stack is running, stop it first to free the API port.
2. In `backend/`, export the following environment variables for the Java process and run `sh ./mvnw spring-boot:run` (PowerShell `./mvnw.cmd spring-boot:run`). Compose reads `.env` for itself. A locally launched Java process reads its shell environment.

   | Variable | Value for local development |
   | --- | --- |
   | `SPRING_DATASOURCE_URL` | `jdbc:postgresql://127.0.0.1:5432/creatorhub`, adjusted for your port and database |
   | `SPRING_DATASOURCE_USERNAME` | Value of `POSTGRES_USER` |
   | `SPRING_DATASOURCE_PASSWORD` | Value of `POSTGRES_PASSWORD` |
   | `SPRING_PROFILES_ACTIVE` | Optional. Set to `dev` for local development. |

3. In `frontend/`, run `npm ci` followed by `npm run dev`, then open [the Vite server](http://localhost:5173). Vite proxies `/api` to `http://127.0.0.1:8080`. Set `API_PROXY_TARGET` in the Vite process environment if your API listens elsewhere. `VITE_API_TIMEOUT_MS` optionally changes the browser's API deadline from its default of 5000 ms. Values prefixed with `VITE_` are public.

Select the `prod` backend profile in deployment to enable structured JSON console logging. The integration tests select `test` and obtain their database configuration from Testcontainers.

## Run checks

```sh
cd backend
sh ./mvnw verify
```

On Windows, use `./mvnw.cmd verify`. The PostgreSQL integration test starts its own container. In a separate shell from the root, run the frontend checks.

```sh
cd frontend
npm ci
npm run typecheck
npm run lint
npm test
npm run format:check
npm run build
```

## Design and roadmap

- [Architecture](docs/architecture.md) and [decisions](docs/adr/)
- [Database](docs/database.md) and [security](docs/security.md)
- [Requirements](docs/requirements.md), [roadmap](PLANS.md), and [future payments](docs/payments.md)
- [OpenAPI contract](docs/openapi.yaml)
