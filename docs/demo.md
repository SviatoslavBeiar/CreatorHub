# Portfolio demo walkthrough

The existing local demonstration uses four fictional profiles, original AI-generated portraits and generated travel and technology illustrations. The sample dataset was prepared through the supported application API, email verification, publishing, media upload and social interaction workflows. Its bootstrap was explicitly limited to the local development runtime and produced the same entity counts on a repeat run. The private credentials, generated assets and bootstrap files are kept in the developer's ignored local directory. A fresh clone begins with an empty application dataset. Follow the [manual workflow guide](manual-verification.md) to create a comparable demo.

## Demo identities

| Fictional account | Username              | Role in the walkthrough                                |
| ----------------- | --------------------- | ------------------------------------------------------ |
| Olivia Bennett    | `olivia_bennett_demo` | Travel and photography creator                         |
| Daniel Morgan     | `daniel_morgan_demo`  | Software engineering and technology creator            |
| Emma Wilson       | `emma_wilson_demo`    | Regular account and free follower of both creators     |
| James Carter      | `james_carter_demo`   | Regular account, follower and Sandbox membership buyer |

Use the local ignored credentials file for the existing accounts. The usernames above describe the sample dataset and are safe for documentation. Email verification uses Mailpit in local development.

## Creator storefronts and post routes

The following URLs assume the demo exists at `http://127.0.0.1:3000`. If recreating the dataset, use the same creator and post slugs to reproduce the routes.

| Creator                                                  | Post                                             | Audience     | Route                                                                                                     |
| -------------------------------------------------------- | ------------------------------------------------ | ------------ | --------------------------------------------------------------------------------------------------------- |
| [Olivia Bennett](http://127.0.0.1:3000/c/olivia-bennett) | A Weekend in the Dolomites                       | Public       | [Open post](http://127.0.0.1:3000/c/olivia-bennett/posts/a-weekend-in-the-dolomites)                      |
| Olivia Bennett                                           | Behind the Lens: My Travel Photography Setup     | Followers    | [Open post](http://127.0.0.1:3000/c/olivia-bennett/posts/behind-the-lens-my-travel-photography-setup)     |
| Olivia Bennett                                           | My Complete Lightroom Editing Workflow           | Paid members | [Open post](http://127.0.0.1:3000/c/olivia-bennett/posts/my-complete-lightroom-editing-workflow)          |
| [Daniel Morgan](http://127.0.0.1:3000/c/daniel-morgan)   | How I Organize My Developer Workspace            | Public       | [Open post](http://127.0.0.1:3000/c/daniel-morgan/posts/how-i-organize-my-developer-workspace)            |
| Daniel Morgan                                            | Five Lessons from Building My First SaaS         | Followers    | [Open post](http://127.0.0.1:3000/c/daniel-morgan/posts/five-lessons-from-building-my-first-saas)         |
| Daniel Morgan                                            | Designing a Production-Ready Spring Boot Backend | Paid members | [Open post](http://127.0.0.1:3000/c/daniel-morgan/posts/designing-a-production-ready-spring-boot-backend) |

Olivia's two tiers are Trail Companion ($7/month) and Expedition Club ($14/month). Daniel's are Builder ($9/month) and Systems Lab ($19/month). Each catalog includes annual offers set at ten times the monthly price. These are sample USD prices in local/Sandbox data.

## Walkthrough

1. Browse `/discover/creators` as a visitor and open both storefronts. Read public content and notice the audience badges and public teasers.
2. Sign in as Emma and visit the [following feed](http://127.0.0.1:3000/feed). The follower-only posts become accessible and the paid posts remain locked. Explore discussion, saved posts and notifications.
3. Sign in as either creator. Visit [Studio](http://127.0.0.1:3000/studio), [posts](http://127.0.0.1:3000/studio/posts), [media](http://127.0.0.1:3000/studio/media), [memberships](http://127.0.0.1:3000/studio/memberships) and [analytics](http://127.0.0.1:3000/studio/analytics). Owners can inspect and edit their own content and offers.
4. Review the [Stripe Sandbox setup](payments.md#sandbox-setup-and-smoke-test) and Studio Monetization. The supplied captures show Olivia's connection progressing from outstanding requirements through hosted onboarding to synchronized readiness. A subsequent Checkout return as James shows a confirmed $14.00 initial Sandbox payment for Expedition Club and an active provider subscription. Use only a separate test account and a deliberate manual hosted Checkout if recreating the payment workflow. Existing purchases can be refreshed through the membership workspace.
5. Open Olivia's premium Lightroom post. Compare the locked preview as Emma with the full content and image available to an entitled account. Subscription status and verified paid coverage determine current access. The supplied full-content capture illustrates the authorized view. The screenshots do not establish that James completed purchases for both creators.
6. Using an authorized staff account, review the [moderation queue](http://127.0.0.1:3000/moderation/cases) and [administration overview](http://127.0.0.1:3000/admin). The captures show actual rendered case filters, a resolved post case, operational metrics and audit activity. Use isolated accounts and test records for consequential moderation actions.

## Verification record

The original local fixture was verified with four account sign-ins, two storefronts, four tiers, six posts with image attachments, four follows, six comments and replies, six likes and six bookmarks. A rerun preserved those counts. The browser checks covered decoded images, desktop and 390 px layouts, owner Studio, public and follower access and locked premium content before payment. The initial local fixture preparation preserved existing record identities and payment fingerprints. The later user-supplied screenshots document Olivia's Sandbox payment and readiness, and a paid article's full-content display at the captured time. They do not establish a current entitlement or a Daniel purchase.

[All 12 screenshot descriptions](screenshots/README.md) · [Local setup](local-development.md) · [Project verification roadmap](../PLANS.md)
