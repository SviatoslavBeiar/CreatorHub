# Manual feature verification

Use the [local development guide](local-development.md) to start the application. Exercise destructive actions and payment lifecycle tests only in isolated test accounts or environments.

## Verify user profiles manually

Sign in and open `/settings/profile`. Edit the profile and upload a JPEG or PNG avatar and cover. Open `/profile` and reload to verify persistence. Set the profile to Public in `/settings/privacy`, then open `/u/USERNAME` and search for it at `/discover` in a separate anonymous window. Change visibility to Registered users or Private and repeat the check. For deactivation, use a separate test account in `/settings/account`, confirm with its current password, and verify that it cannot sign back in. [Profile contract](profile-contract.md)

## Verify creator flows manually

Sign in with a verified test account and open `/become-a-creator`. Complete onboarding to create a draft, then edit its text, categories, links and images at `/studio/profile`. Open the private preview at `/studio/preview` and choose Publish creator page. Open `/c/SLUG` in a separate window and find it at `/discover/creators`. Sign in with a separate eligible account to follow the page, then check `/following` and the creator's follower count. Withdraw the page to confirm anonymous reads, search and direct media no longer return it. The same Docker, Java 25 and Vite instructions apply to these endpoints. [Creator contract](creator-contract.md)

## Verify membership tiers manually

Sign in with an eligible creator and open [Studio Memberships](http://127.0.0.1:3000/studio/memberships). Create a tier draft with a name, description and ordered benefits. Add a monthly or yearly offer with one of USD, EUR, PLN or GBP. The first stored price locks the catalog currency. Change an offer from its price history page and check that the original version is retired and still listed.

Preview the tier and publish it. Publish the creator page separately, then open `/c/SLUG` in a private window to check the current offers, billing intervals and annual savings. Withdraw the tier to hide it, or archive it to retire its offers and keep history. Published offers can be purchased when the creator and Stripe Sandbox configuration are ready. [Membership contract](membership-contract.md)

Use the Docker Compose or standalone Java 25 and Vite startup instructions above. For an isolated smoke run with fresh credentials, use the Compose CI smoke command below.

## Verify posts manually

Sign in as a verified creator and open [Studio Posts](http://127.0.0.1:3000/studio/posts). Create a draft with text and tags, save, and use private preview. Publish it and visit `/c/CREATOR_SLUG/posts/POST_SLUG` in a separate window. The creator page must also be published.

For a followers-only post, enter a teaser intended for public display. In a separate account, open the post before following, then follow and verify that the body appears and that the post is listed at [Following Feed](http://127.0.0.1:3000/feed). Unfollow to verify that access is removed. For a paid post, compare its locked teaser as a guest with the body and attachments as a qualifying Sandbox subscriber. Selected-tier posts require the exact purchased tier. [Post contract](post-contract.md) · [Entitlement policy](adr/0016-paid-content-entitlements.md)

## Verify engagement manually

From a published public post, sign in with a separate verified account to comment, reply, edit, like, and save it. Reopen the post as a guest to check visible discussion and sign-in prompts. As the creator, pin a root and hide and restore a test comment. Open [Saved Posts](http://127.0.0.1:3000/saved) to see your own bookmarks. Save a discoverable premium post as a nonmember and verify that only the teaser is available. If a saved post is later withdrawn, its generic unavailable entry can still be removed. [Engagement ADR](adr/0017-community-engagement.md)

## Verify notifications manually

Use a separate verified account to follow a test creator, then publish a test post as that creator. Open the notification bell or [Notification Center](http://127.0.0.1:3000/notifications) to see each account's own events. Mark an item read and reload to verify the unread count. Use [Notification settings](http://127.0.0.1:3000/settings/notifications) to opt into supported billing emails. The isolated Stripe adapter tests verify delivery through [test Mailpit](http://127.0.0.1:8325). The default Compose runtime uses [its own Mailpit](http://127.0.0.1:8025). [Notification ADR](adr/0018-notifications-outbox.md)

## Verify Creator Studio analytics

Open [Creator Studio Analytics](http://127.0.0.1:3000/studio/analytics) as a creator. Select a reporting range and timezone, then compare the period's successful collections with payment records in the same currency. Recurring figures and current audience are snapshots. Use the export controls to download revenue, tier or content results for the same range. Compare the eligible creator's report against a separate account to confirm each workspace displays its own data. [Analytics metric contract](adr/0019-creator-analytics.md)

## Verify the Media Library

Sign in as a verified creator and open [Media Library](http://127.0.0.1:3000/studio/media). Upload a supported image or a short audio or video file and confirm it appears with its byte size. Open a post draft, select the uploaded asset and save the attachment. Preview privately, then publish the post and open it as a visitor. For a followers-only post, use a separate account to verify that the attachment appears after following and is removed after unfollowing.

Uploads use the same-origin Nginx or Vite proxy. Nginx permits up to 251 MiB for the library request and keeps the existing 11 MiB limit on other API paths. The servlet writes multipart data to disk, up to 250 MiB per file and 251 MiB per request. Category limits and the creator quota may be lowered through the environment. Allow temporary disk space for request bodies and normalized images. No new external service or key is needed. [Media contract](media-contract.md)

## Verify Stripe Connect

Open [Studio Monetization](http://127.0.0.1:3000/studio/monetization) as an eligible creator. With the default configuration it reports Stripe unavailable. To connect a Sandbox account, configure the ignored runtime environment file, authenticate Stripe CLI to the intended Sandbox, and forward Connect events. Use Stripe-hosted onboarding and review the payment and payout indicators independently after returning to CreatorHub. [Connect setup and smoke test](payments.md#sandbox-setup-and-smoke-test)

Sandbox checkout is a separate opt-in. It supports eligible Poland Sandbox creators with published monthly or yearly PLN or USD offers. Start the matched platform webhook listener and set the trusted frontend URL before testing. The same standalone Java and Vite workflow can use Sandbox Checkout by setting the backend properties in the ignored environment and forwarding webhooks to port `8081`. [Sandbox Checkout setup and recovery](payments.md#sandbox-checkout-and-initial-payment)

Subscribers can manage their current Stripe memberships in [Purchased memberships](http://127.0.0.1:3000/settings/memberships) and review [payment history](http://127.0.0.1:3000/settings/payments). Set a dedicated Sandbox Billing Portal configuration and enable scheduled reconciliation only in environments that can use the matching Stripe Sandbox. [Lifecycle setup](payments.md#subscription-lifecycle)

For standalone development, set the Stripe variables in the backend IntelliJ IDEA run configuration and keep them out of checked-in project settings. Use `CREATORHUB_AUTH_FRONTEND_URL=http://127.0.0.1:5173`, backend port `8081` and the existing Vite `API_PROXY_TARGET=http://127.0.0.1:8081` in WebStorm. Forward the listener to port `8081` for the standalone backend. Both Studio callback URLs derive from the configured frontend origin unless explicitly set to the same exact routes.

For the deterministic browser suite on Windows, set `JAVA_HOME` to Java 25 and use the isolated environment and port settings in [Run checks](local-development.md#run-checks), including a dedicated `AUTH_KEY_DIRECTORY`. The runner starts Java and Vite against real PostgreSQL, Mailpit and storage with a test-only Stripe gateway. It retains the isolated volumes for inspection and does not use a Stripe account.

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

Open [administration](http://127.0.0.1:3000/admin), [user management](http://127.0.0.1:3000/admin/users), and the [audit log](http://127.0.0.1:3000/admin/audit-logs) as an administrator. [Account moderation](http://127.0.0.1:3000/moderation) is available to moderators and administrators. To verify the workflow manually, use a separate ordinary account, suspend it from administration, confirm its prior session is rejected, restore it, sign in again, and inspect both audit events. [Authorization contract](authorization-contract.md)

## Verify reporting and moderation

In an isolated runtime, sign in as a regular account and report a readable post from its public detail page. Check its status in Reports. Open Moderation → Cases as authorized staff, claim the case and record a reason for a decision. Confirm restricted content is unavailable in public views, then restore it from the resolved case. The creator's publication state and audience still apply. Open Administration for operational counts and the read-only, currency-separated financial overview. [Administration and moderation](administration-moderation.md)
