import { createBrowserRouter, type RouteObject } from 'react-router';

import { WorkspaceRoutes } from '@/features/admin/workspace-routes';
import { GuestRoutes, ProtectedRoutes } from '@/features/auth/auth-routes';
import { ProfileSkeleton } from '@/features/profile/profile-ui';
import { ApplicationErrorPage } from '@/pages/application-error-page';
import {
  ForgotPasswordPage,
  LoginPage,
  RegisterPage,
  ResetPasswordPage,
  VerifyEmailPage,
} from '@/pages/auth-pages';
import { HealthPage } from '@/pages/health-page';
import {
  CreatorDiscoveryPage,
  FollowingPage,
} from '@/pages/creator-discovery-pages';
import { DiscoverPeoplePage } from '@/pages/discover-people-page';
import { LandingPage } from '@/pages/landing-page';
import { NotFoundPage } from '@/pages/not-found-page';
import { PersonalProfilePage, PublicProfilePage } from '@/pages/profile-pages';
import { PublicCreatorPage } from '@/pages/public-creator-page';

export const routes: RouteObject[] = [
  {
    path: '/',
    errorElement: <ApplicationErrorPage />,
    hydrateFallbackElement: <ProfileSkeleton label="Loading CreatorHub…" />,
    children: [
      { index: true, element: <LandingPage /> },
      { path: 'status', element: <HealthPage /> },
      { path: 'verify-email', element: <VerifyEmailPage /> },
      { path: 'reset-password', element: <ResetPasswordPage /> },
      { path: 'u/:username', element: <PublicProfilePage /> },
      { path: 'discover', element: <DiscoverPeoplePage /> },
      {
        path: 'become-a-creator',
        lazy: async () => ({
          Component: (await import('@/pages/creator-onboarding-pages'))
            .BecomeCreatorPage,
        }),
      },
      { path: 'c/:slug', element: <PublicCreatorPage /> },
      {
        path: 'c/:creatorSlug/posts',
        lazy: async () => ({
          Component: (await import('@/pages/post-reader-pages'))
            .CreatorTimelinePage,
        }),
      },
      {
        path: 'c/:creatorSlug/posts/:postSlug',
        lazy: async () => ({
          Component: (await import('@/pages/post-reader-pages')).PublicPostPage,
        }),
      },
      { path: 'discover/creators', element: <CreatorDiscoveryPage /> },
      {
        element: <GuestRoutes />,
        children: [
          { path: 'login', element: <LoginPage /> },
          { path: 'register', element: <RegisterPage /> },
          { path: 'forgot-password', element: <ForgotPasswordPage /> },
        ],
      },
      {
        element: <ProtectedRoutes />,
        children: [
          {
            path: 'dashboard',
            lazy: async () => ({
              Component: (await import('@/pages/account-pages')).DashboardPage,
            }),
          },
          { path: 'profile', element: <PersonalProfilePage /> },
          {
            path: 'creator/onboarding',
            lazy: async () => ({
              Component: (await import('@/pages/creator-onboarding-pages'))
                .CreatorOnboardingPage,
            }),
          },
          { path: 'following', element: <FollowingPage /> },
          {
            path: 'notifications',
            lazy: async () => ({
              Component: (await import('@/pages/notification-pages'))
                .NotificationCenterPage,
            }),
          },
          {
            path: 'reports',
            lazy: async () => ({
              Component: (await import('@/pages/my-reports-page'))
                .MyReportsPage,
            }),
          },
          {
            path: 'settings/notifications',
            lazy: async () => ({
              Component: (await import('@/pages/notification-pages'))
                .NotificationSettingsPage,
            }),
          },
          {
            path: 'saved',
            lazy: async () => ({
              Component: (await import('@/pages/saved-posts-page'))
                .SavedPostsPage,
            }),
          },
          {
            path: 'feed',
            lazy: async () => ({
              Component: (await import('@/pages/post-reader-pages'))
                .FollowingFeedPage,
            }),
          },
          {
            path: 'settings/profile',
            lazy: async () => ({
              Component: (await import('@/pages/profile-settings-pages'))
                .ProfileSettingsPage,
            }),
          },
          {
            path: 'settings/privacy',
            lazy: async () => ({
              Component: (await import('@/pages/profile-settings-pages'))
                .PrivacySettingsPage,
            }),
          },
          {
            path: 'settings/account',
            lazy: async () => ({
              Component: (await import('@/pages/profile-settings-pages'))
                .AccountSettingsPage,
            }),
          },
          {
            path: 'settings/security',
            lazy: async () => ({
              Component: (await import('@/pages/account-pages')).SecurityPage,
            }),
          },
          {
            path: 'settings/sessions',
            lazy: async () => ({
              Component: (await import('@/pages/account-pages')).SessionsPage,
            }),
          },
          {
            path: 'settings/payments',
            lazy: async () => ({
              Component: (await import('@/pages/billing-pages')).PaymentsPage,
            }),
          },
          {
            path: 'settings/memberships',
            lazy: async () => ({
              Component: (await import('@/pages/subscription-pages'))
                .PurchasedMembershipsPage,
            }),
          },
          {
            path: 'settings/memberships/return',
            lazy: async () => ({
              Component: (await import('@/pages/subscription-pages'))
                .BillingPortalReturnPage,
            }),
          },
          {
            path: 'settings/memberships/:membershipId',
            lazy: async () => ({
              Component: (await import('@/pages/subscription-pages'))
                .MembershipDetailsPage,
            }),
          },
          {
            path: 'checkout/success',
            lazy: async () => ({
              Component: (await import('@/pages/billing-pages'))
                .CheckoutSuccessPage,
            }),
          },
          {
            path: 'checkout/cancel',
            lazy: async () => ({
              Component: (await import('@/pages/billing-pages'))
                .CheckoutCancelPage,
            }),
          },
          {
            path: 'studio',
            lazy: async () => ({
              Component: (await import('@/pages/creator-studio-pages'))
                .CreatorStudioRoutes,
            }),
            children: [
              {
                index: true,
                lazy: async () => ({
                  Component: (await import('@/pages/creator-studio-pages'))
                    .CreatorStudioPage,
                }),
              },
              {
                path: 'profile',
                lazy: async () => ({
                  Component: (await import('@/pages/creator-studio-pages'))
                    .CreatorStudioProfilePage,
                }),
              },
              {
                path: 'analytics',
                lazy: async () => ({
                  Component: (await import('@/pages/creator-analytics-page'))
                    .CreatorAnalyticsPage,
                }),
              },
              {
                path: 'preview',
                lazy: async () => ({
                  Component: (await import('@/pages/creator-studio-pages'))
                    .CreatorStudioPreviewPage,
                }),
              },
              {
                path: 'media',
                lazy: async () => ({
                  Component: (await import('@/pages/media-library-page'))
                    .MediaLibraryPage,
                }),
              },
              {
                path: 'monetization',
                lazy: async () => ({
                  Component: (await import('@/pages/monetization-pages'))
                    .MonetizationPage,
                }),
              },
              {
                path: 'monetization/return',
                lazy: async () => ({
                  Component: (await import('@/pages/monetization-pages'))
                    .MonetizationReturnPage,
                }),
              },
              {
                path: 'monetization/refresh',
                lazy: async () => ({
                  Component: (await import('@/pages/monetization-pages'))
                    .MonetizationRefreshPage,
                }),
              },
              {
                path: 'posts',
                lazy: async () => ({
                  Component: (await import('@/pages/studio-post-pages'))
                    .StudioPostsPage,
                }),
              },
              {
                path: 'posts/new',
                lazy: async () => ({
                  Component: (await import('@/pages/studio-post-pages'))
                    .NewPostPage,
                }),
              },
              {
                path: 'posts/:postId/edit',
                lazy: async () => ({
                  Component: (await import('@/pages/studio-post-pages'))
                    .EditPostPage,
                }),
              },
              {
                path: 'posts/:postId/preview',
                lazy: async () => ({
                  Component: (await import('@/pages/studio-post-pages'))
                    .PostPreviewPage,
                }),
              },
              {
                path: 'memberships',
                lazy: async () => ({
                  Component: (await import('@/pages/membership-pages'))
                    .MembershipsPage,
                }),
              },
              {
                path: 'memberships/new',
                lazy: async () => ({
                  Component: (await import('@/pages/membership-pages'))
                    .NewMembershipPage,
                }),
              },
              {
                path: 'memberships/:tierId',
                lazy: async () => ({
                  Component: (await import('@/pages/membership-pages'))
                    .EditMembershipPage,
                }),
              },
              {
                path: 'memberships/:tierId/prices',
                lazy: async () => ({
                  Component: (await import('@/pages/membership-pages'))
                    .MembershipPricesPage,
                }),
              },
              {
                path: 'memberships/:tierId/preview',
                lazy: async () => ({
                  Component: (await import('@/pages/membership-pages'))
                    .MembershipPreviewPage,
                }),
              },
            ],
          },
          {
            path: 'admin',
            element: <WorkspaceRoutes workspace="admin" />,
            children: [
              {
                index: true,
                lazy: async () => ({
                  Component: (await import('@/pages/admin-overview-page'))
                    .AdminOverviewPage,
                }),
              },
              {
                path: 'users',
                lazy: async () => {
                  const { AdminUsersPage } =
                    await import('@/pages/admin-users-page');
                  return { element: <AdminUsersPage workspace="admin" /> };
                },
              },
              {
                path: 'users/:userId',
                lazy: async () => {
                  const { AdminUserPage } =
                    await import('@/pages/admin-user-page');
                  return { element: <AdminUserPage workspace="admin" /> };
                },
              },
              {
                path: 'audit-logs',
                lazy: async () => ({
                  Component: (await import('@/pages/admin-audit-page'))
                    .AdminAuditPage,
                }),
              },
              {
                path: 'finance',
                lazy: async () => ({
                  Component: (await import('@/pages/admin-finance-page'))
                    .AdminFinancePage,
                }),
              },
            ],
          },
          {
            path: 'moderation',
            element: <WorkspaceRoutes workspace="moderation" />,
            children: [
              {
                index: true,
                lazy: async () => {
                  const { AdminUsersPage } =
                    await import('@/pages/admin-users-page');
                  return { element: <AdminUsersPage workspace="moderation" /> };
                },
              },
              {
                path: 'users/:userId',
                lazy: async () => {
                  const { AdminUserPage } =
                    await import('@/pages/admin-user-page');
                  return { element: <AdminUserPage workspace="moderation" /> };
                },
              },
              {
                path: 'cases',
                lazy: async () => ({
                  Component: (await import('@/pages/moderation-cases-page'))
                    .ModerationCasesPage,
                }),
              },
              {
                path: 'cases/:caseId',
                lazy: async () => ({
                  Component: (await import('@/pages/moderation-case-page'))
                    .ModerationCasePage,
                }),
              },
            ],
          },
        ],
      },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
];

export const router = createBrowserRouter(routes);
