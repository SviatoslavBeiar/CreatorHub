# CreatorHub
<img width="1877" height="961" alt="image" src="https://github.com/user-attachments/assets/8b70cf25-169c-4ac6-919a-620d5fa6d44a" />

CreatorHub is a React and Spring Boot application for a creator membership platform. It supports account registration, personal profiles, creator onboarding and publishing, free following, membership catalogs, posts and private media, role-based administration, and optional Stripe Connect Sandbox onboarding. PostgreSQL 18 and Liquibase own relational persistence.

## Start with Docker Compose

Prerequisites are Docker with its engine running and the Compose v2 plugin.

1. Copy `.env.example` to `.env` and fill in `POSTGRES_PASSWORD` with a local password.
2. With Java 25, run `java scripts/GenerateDevAuthKeys.java` from the repository root. Keep the generated files in `.local/auth-keys` across restarts. On POSIX, `export CREATORHUB_BACKEND_USER="$(id -u):$(id -g)"` lets the unprivileged container read the owner-only key.
3. Generate separate development storage credentials with `java scripts/GenerateDevMediaCredentials.java` under the same OS account that runs Compose. Keep the ignored `.local/media.env` file across restarts. The generator preserves an existing file.
4. Run `docker compose up -d --build --wait` from the repository root. In the existing workspace use `docker compose --env-file .local/runtime.env -p creatorhub-runtime up -d --build --wait`.
5. Open [CreatorHub](http://127.0.0.1:3000), register, and retrieve the verification link in [Mailpit](http://127.0.0.1:8025). Use the configured frontend origin exactly so that browser mutations pass the trusted-origin check. The original health UI is at `/status`.

```sh
curl --fail http://127.0.0.1:3000/api/health
# {"status":"UP"}
```

The host ports bind to loopback. The SeaweedFS S3 API listens at `http://127.0.0.1:9000` by default, with no administration console published. The browser requests images through CreatorHub. Change `FRONTEND_PORT`, `BACKEND_PORT`, `POSTGRES_PORT`, or `CREATORHUB_MEDIA_PORT` in `.env` when needed. Run `docker compose down` to stop the stack. The named database and object storage volumes persist across restarts. The database initialization credentials apply when the volume is created. If you change the password after initialization, update the PostgreSQL role as well.

## Develop locally

Prerequisites are a Java 25 JDK, Node.js 26 with npm, and a Docker engine for PostgreSQL and Testcontainers. The backend's Maven Wrapper downloads Maven on first use. On Linux and macOS, install `unzip` so the wrapper can extract the checksummed distribution.

1. Complete the environment, signing key, and storage credential setup above. Run `docker compose up -d --wait postgres mailpit storage`, or keep the existing runtime stack and use the alternate application ports below.
2. In IntelliJ IDEA, import `backend/pom.xml`, use JDK 25, and run `com.creatorhub.CreatorHubApplication` with the following environment. From the terminal in `backend/`, run `sh ./mvnw spring-boot:run` or PowerShell `./mvnw.cmd spring-boot:run`. Set `JAVA_HOME` to the JDK 25 installation for the wrapper.

   | Variable | Value for local development |
   | --- | --- |
   | `SPRING_DATASOURCE_URL` | `jdbc:postgresql://127.0.0.1:5432/creatorhub`, adjusted for your port and database |
   | `SPRING_DATASOURCE_USERNAME` | Value of `POSTGRES_USER` |
   | `SPRING_DATASOURCE_PASSWORD` | Value of `POSTGRES_PASSWORD` |
   | `SPRING_PROFILES_ACTIVE` | `dev` |
   | `SERVER_ADDRESS` / `SERVER_PORT` | `127.0.0.1` / `8081` |
   | `CREATORHUB_AUTH_PRIVATE_KEY` | `file:D:/CreatorHub/.local/auth-keys/private.pem` |
   | `CREATORHUB_AUTH_PUBLIC_KEY` | `file:D:/CreatorHub/.local/auth-keys/public.pem` |
   | `CREATORHUB_AUTH_FRONTEND_URL` | `http://127.0.0.1:5173` |
   | `SPRING_MAIL_HOST` / `SPRING_MAIL_PORT` | `127.0.0.1` / `1025` |
   | `CREATORHUB_MEDIA_ENDPOINT` | `http://127.0.0.1:9000`, adjusted for your storage port |
   | `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` | Load from `.local/media.env` in the run configuration |

3. In WebStorm, open `frontend/` and use Node 26. Run `npm ci`, set `API_PROXY_TARGET=http://127.0.0.1:8081` in the npm run configuration, and run `npm run dev -- --host 127.0.0.1`. Open [the Vite server](http://127.0.0.1:5173). In PowerShell, use `$env:API_PROXY_TARGET='http://127.0.0.1:8081'` and `npm.cmd run dev -- --host 127.0.0.1`. `VITE_API_TIMEOUT_MS` optionally changes the browser's API deadline from its default of 5000 ms. Values prefixed with `VITE_` are public.

For the IntelliJ run configuration, select the backend module with JDK 25 and set its working directory to `backend/`. For a terminal launch with those same environment values, run `./mvnw.cmd verify` and then `java -jar target/creatorhub.jar` from `backend/`. In WebStorm, use the `dev` script from `frontend/package.json` with working directory `frontend/` and arguments `-- --host 127.0.0.1 --port 5173 --strictPort`. Verify the development proxy at `http://127.0.0.1:5173/api/health`.

Use the `prod` backend profile with a trusted HTTPS frontend origin, securely mounted RSA keys, a real SMTP relay, and a private S3-compatible bucket configured over HTTPS. Supply dedicated storage credentials scoped to bucket objects and keep storage administration outside the browser. The S3 client can use MinIO or an equivalent compatible service. Mailpit is for local development. Integration tests select `test` and obtain their database configuration from Testcontainers.

## Verify user profiles manually

Sign in and open `/settings/profile`. Edit the profile and upload a JPEG or PNG avatar and cover. Open `/profile` and reload to verify persistence. Set the profile to Public in `/settings/privacy`, then open `/u/USERNAME` and search for it at `/discover` in a separate anonymous window. Change visibility to Registered users or Private and repeat the check. For deactivation, use a separate test account in `/settings/account`, confirm with its current password, and verify that it cannot sign back in. [Profile contract](docs/profile-contract.md)

## Verify creator flows manually

Sign in with a verified test account and open `/become-a-creator`. Complete onboarding to create a draft, then edit its text, categories, links and images at `/studio/profile`. Open the private preview at `/studio/preview` and choose Publish creator page. Open `/c/SLUG` in a separate window and find it at `/discover/creators`. Sign in with a separate eligible account to follow the page, then check `/following` and the creator's follower count. Withdraw the page to confirm anonymous reads, search and direct media no longer return it. The same Docker, Java 25 and Vite instructions apply to these endpoints. [Creator contract](docs/creator-contract.md)

## Verify membership tiers manually

Sign in with an eligible creator and open [Studio Memberships](http://127.0.0.1:3000/studio/memberships). Create a tier draft with a name, description and ordered benefits. Add a monthly or yearly offer with one of USD, EUR, PLN or GBP. The first stored price locks the catalog currency. Change an offer from its price history page and check that the original version is retired and still listed.

Preview the tier and publish it. Publish the creator page separately, then open `/c/SLUG` in a private window to check the current offers, billing intervals and annual savings. Withdraw the tier to hide it, or archive it to retire its offers and keep history. The membership catalog is informational. [Membership contract](docs/membership-contract.md)

Use the Docker Compose or standalone Java 25 and Vite startup instructions above. For an isolated smoke run with fresh credentials, use the Compose CI smoke command below.

## Verify posts manually

Sign in as a verified creator and open [Studio Posts](http://127.0.0.1:3000/studio/posts). Create a draft with text and tags, save, and use private preview. Publish it and visit `/c/CREATOR_SLUG/posts/POST_SLUG` in a separate window. The creator page must also be published.

For a followers-only post, enter a teaser intended for public display. In a separate account, open the post before following, then follow and verify that the body appears and that the post is listed at [Following Feed](http://127.0.0.1:3000/feed). Unfollow to verify that access is removed. For a paid post, compare its locked teaser as a guest with the body and attachments as a qualifying Sandbox subscriber. Selected-tier posts require the exact purchased tier. [Post contract](docs/post-contract.md) · [Entitlement policy](docs/adr/0016-paid-content-entitlements.md)

## Verify engagement manually

From a published public post, sign in with a separate verified account to comment, reply, edit, like, and save it. Reopen the post as a guest to check visible discussion and sign-in prompts. As the creator, pin a root and hide and restore a test comment. Open [Saved Posts](http://127.0.0.1:3000/saved) to see your own bookmarks. Save a discoverable premium post as a nonmember and verify that only the teaser is available. If a saved post is later withdrawn, its generic unavailable entry can still be removed. [Engagement ADR](docs/adr/0017-community-engagement.md)

## Verify notifications manually

Use a separate verified account to follow a test creator, then publish a test post as that creator. Open the notification bell or [Notification Center](http://127.0.0.1:3000/notifications) to see each account's own events. Mark an item read and reload to verify the unread count. Use [Notification settings](http://127.0.0.1:3000/settings/notifications) to opt into supported billing emails. The isolated Stripe adapter tests verify delivery through [test Mailpit](http://127.0.0.1:8325). The default Compose runtime uses [its own Mailpit](http://127.0.0.1:8025). [Notification ADR](docs/adr/0018-notifications-outbox.md)

## Verify Creator Studio analytics

Open [Creator Studio Analytics](http://127.0.0.1:3000/studio/analytics) as a creator. Select a reporting range and timezone, then compare the period's successful collections with payment records in the same currency. Recurring figures and current audience are snapshots. Use the export controls to download revenue, tier or content results for the same range. Compare the eligible creator's report against a separate account to confirm each workspace displays its own data. [Analytics metric contract](docs/adr/0019-creator-analytics.md)

## Verify the Media Library

Sign in as a verified creator and open [Media Library](http://127.0.0.1:3000/studio/media). Upload a supported image or a short audio or video file and confirm it appears with its byte size. Open a post draft, select the uploaded asset and save the attachment. Preview privately, then publish the post and open it as a visitor. For a followers-only post, use a separate account to verify that the attachment appears after following and is removed after unfollowing.

Uploads use the same-origin Nginx or Vite proxy. Nginx permits up to 251 MiB for the library request and keeps the existing 11 MiB limit on other API paths. The servlet writes multipart data to disk, up to 250 MiB per file and 251 MiB per request. Category limits and the creator quota may be lowered through the environment. Allow temporary disk space for request bodies and normalized images. No new external service or key is needed. [Media contract](docs/media-contract.md)

## Verify Stripe Connect

Open [Studio Monetization](http://127.0.0.1:3000/studio/monetization) as an eligible creator. With the default configuration it reports Stripe unavailable. To connect a Sandbox account, configure the ignored runtime environment file, authenticate Stripe CLI to the intended Sandbox, and forward Connect events. Use Stripe-hosted onboarding and review the payment and payout indicators independently after returning to CreatorHub. [Connect setup and smoke test](docs/payments.md#sandbox-setup-and-smoke-test)

Sandbox checkout is a separate opt-in. It supports eligible Poland Sandbox creators with published monthly or yearly PLN or USD offers. Start the matched platform webhook listener and set the trusted frontend URL before testing. The same standalone Java and Vite workflow can use Sandbox Checkout by setting the backend properties in the ignored environment and forwarding webhooks to port `8081`. [Sandbox Checkout setup and recovery](docs/payments.md#sandbox-checkout-and-initial-payment)

Subscribers can manage their current Stripe memberships in [Purchased memberships](http://127.0.0.1:3000/settings/memberships) and review [payment history](http://127.0.0.1:3000/settings/payments). Set a dedicated Sandbox Billing Portal configuration and enable scheduled reconciliation only in environments that can use the matching Stripe Sandbox. [Lifecycle setup](docs/payments.md#subscription-lifecycle)

For standalone development, set the Stripe variables in the backend IntelliJ IDEA run configuration and keep them out of checked-in project settings. Use `CREATORHUB_AUTH_FRONTEND_URL=http://127.0.0.1:5173`, backend port `8081` and the existing Vite `API_PROXY_TARGET=http://127.0.0.1:8081` in WebStorm. Forward the listener to port `8081` for the standalone backend. Both Studio callback URLs derive from the configured frontend origin unless explicitly set to the same exact routes.

For the deterministic browser suite on Windows, set `JAVA_HOME` to Java 25 and use the isolated environment and port settings in [Run checks](#run-checks), including a dedicated `AUTH_KEY_DIRECTORY`. The runner starts Java and Vite against real PostgreSQL, Mailpit and storage with a test-only Stripe gateway. It retains the isolated volumes for inspection and does not use a Stripe account.

```powershell
powershell -NoProfile -File e2e/verify-monetization.ps1 -EnvironmentFile .local/e2e.env -Project creatorhub-e2e-stripe
```

Run the checkout browser scenario against the real application, isolated PostgreSQL and private object storage. The test-only Stripe adapter exercises verified purchase, expiry, failed renewal and recovery, tier isolation, protected playback and downloads, withdrawal, and account switching without sending any requests to Stripe.

```powershell
powershell -NoProfile -File e2e/verify-monetization.ps1 -EnvironmentFile .local/e2e.env -Project creatorhub-e2e-checkout -Checkout
```

## Initialize the first administrator

Sign up, verify the intended account with Mailpit, and sign in. In the browser's Network panel, find `user.id` in the response to `POST /api/v1/auth/login`. From the repository root, run the following command and replace `ACCOUNT_UUID` with that verified account's UUID.

```sh
docker compose --env-file .local/runtime.env -p creatorhub-runtime run --rm --no-deps -e SPRING_PROFILES_ACTIVE=dev,admin-bootstrap backend --creatorhub.bootstrap.user-id=ACCOUNT_UUID
```

In IntelliJ IDEA, duplicate the backend run configuration, use the same local database and key environment, set `SPRING_PROFILES_ACTIVE=dev,admin-bootstrap`, and pass `--creatorhub.bootstrap.user-id=ACCOUNT_UUID` as a program argument. Run this configuration once. For production use `prod,admin-bootstrap` with the production configuration. The command exits when finished and requires a fresh sign-in to use the administrator role. It refuses to run again after successful setup.

Open [administration](http://127.0.0.1:3000/admin), [user management](http://127.0.0.1:3000/admin/users), and the [audit log](http://127.0.0.1:3000/admin/audit-logs) as an administrator. [Account moderation](http://127.0.0.1:3000/moderation) is available to moderators and administrators. To verify the workflow manually, use a separate ordinary account, suspend it from administration, confirm its prior session is rejected, restore it, sign in again, and inspect both audit events. [Authorization contract](docs/authorization-contract.md)

## Verify reporting and moderation

In an isolated runtime, sign in as a regular account and report a readable post from its public detail page. Check its status in Reports. Open Moderation → Cases as authorized staff, claim the case and record a reason for a decision. Confirm restricted content is unavailable in public views, then restore it from the resolved case. The creator's publication state and audience still apply. Open Administration for operational counts and the read-only, currency-separated financial overview. [Administration and moderation](docs/administration-moderation.md)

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

For browser tests, use a fresh, separate Compose project and an ignored `.local/e2e.env` with its own PostgreSQL password and ports. Use `FRONTEND_PORT=3300`, `BACKEND_PORT=8380`, `POSTGRES_PORT=55432`, `MAILPIT_WEB_PORT=8325`, `MAILPIT_SMTP_PORT=1125`, `CREATORHUB_MEDIA_PORT=19000` and `CREATORHUB_MEDIA_ENV_FILE=.local/e2e-media.env`. Generate that separate credential file with `java scripts/GenerateDevMediaCredentials.java .local/e2e-media.env`. The tests use isolated accounts and object storage. Choose a new project name with the `creatorhub-e2e-` prefix for each full run.

```sh
docker compose --env-file .local/e2e.env -p creatorhub-e2e-rbac up -d --build --wait
export CREATORHUB_E2E_BOOTSTRAP_PROJECT=creatorhub-e2e-rbac
cd e2e
npm ci
npx playwright install chromium
npm test
cd ..
docker compose --env-file .local/e2e.env -p creatorhub-e2e-rbac down
```

In PowerShell, use `$env:CREATORHUB_E2E_BOOTSTRAP_PROJECT='creatorhub-e2e-rbac'`. To use an installed Chrome, set `PLAYWRIGHT_CHANNEL=chrome` before running the browser tests. The authentication-only suite can target alternate endpoints using `CREATORHUB_E2E_URL` and `CREATORHUB_E2E_MAILPIT`. The authorization and profile journeys require the isolated loopback ports above.

### Compose CI smoke check

From a fresh checkout, run `bash scripts/verify-compose.sh` with Java 25, Docker Compose, OpenSSL and curl available. If the local runtime is already using the default ports, use the following command in Bash.

```sh
FRONTEND_PORT=3400 BACKEND_PORT=8480 POSTGRES_PORT=56432 \
MAILPIT_WEB_PORT=8425 MAILPIT_SMTP_PORT=1425 CREATORHUB_MEDIA_PORT=29000 \
bash scripts/verify-compose.sh
```

The original CI job generated JWT keys but omitted the credentials file that both SeaweedFS and Spring Boot load. The local runtime already had that file from setup. The smoke script creates its own ignored file, JWT key directory, PostgreSQL password and Compose project on each run. Compose validates the configuration, waits for service health, and checks the frontend, same-origin API, Mailpit and S3 bucket privacy. On failure it prints bounded service logs. It removes its temporary files and disposable project volumes on exit.

### Local performance benchmark

The Phase 20 scripts run bounded HTTP, PostgreSQL, Chrome, JVM and media measurements in a dedicated Compose project with synthetic fixtures. Results and generated credentials stay under the ignored `.local/` directory. [Benchmark setup and comparison](docs/performance.md)

## Design and roadmap

Phase 20 follows the Phase 17 redesign and focuses on measured performance. Phase 16 adds private reporting, moderation cases, and operational and financial staff views. Phases 18 and 19 remain deferred. [Frontend design guide](docs/frontend-design.md) · [Administration and moderation](docs/administration-moderation.md) · [Roadmap](PLANS.md)

- [Architecture](docs/architecture.md) and [decisions](docs/adr/)
- [Database](docs/database.md) and [security](docs/security.md)
- [Requirements](docs/requirements.md), [roadmap](PLANS.md), and [future payments](docs/payments.md)
- [OpenAPI contract](docs/openapi.yaml)

<img width="1886" height="827" alt="image" src="https://github.com/user-attachments/assets/51264ea2-8e96-4538-a917-28c377f5e094" />

