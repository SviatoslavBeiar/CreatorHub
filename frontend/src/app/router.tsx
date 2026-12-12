import { createBrowserRouter, type RouteObject } from 'react-router';

import { WorkspaceRoutes } from '@/features/admin/workspace-routes';
import { GuestRoutes, ProtectedRoutes } from '@/features/auth/auth-routes';
import { ProfileSkeleton } from '@/features/profile/profile-ui';
import {
  DashboardPage,
  SecurityPage,
  SessionsPage,
} from '@/pages/account-pages';
import { AdminAuditPage } from '@/pages/admin-audit-page';
import { AdminOverviewPage } from '@/pages/admin-overview-page';
import { AdminUserPage } from '@/pages/admin-user-page';
import { AdminUsersPage } from '@/pages/admin-users-page';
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
import {
  BecomeCreatorPage,
  CreatorOnboardingPage,
} from '@/pages/creator-onboarding-pages';
import {
  CreatorStudioPage,
  CreatorStudioPreviewPage,
  CreatorStudioProfilePage,
  CreatorStudioRoutes,
} from '@/pages/creator-studio-pages';
import { DiscoverPeoplePage } from '@/pages/discover-people-page';
import { LandingPage } from '@/pages/landing-page';
import { NotFoundPage } from '@/pages/not-found-page';
import { PersonalProfilePage, PublicProfilePage } from '@/pages/profile-pages';
import { PublicCreatorPage } from '@/pages/public-creator-page';
import {
  AccountSettingsPage,
  PrivacySettingsPage,
  ProfileSettingsPage,
} from '@/pages/profile-settings-pages';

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
      { path: 'become-a-creator', element: <BecomeCreatorPage /> },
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
          { path: 'dashboard', element: <DashboardPage /> },
          { path: 'profile', element: <PersonalProfilePage /> },
          { path: 'creator/onboarding', element: <CreatorOnboardingPage /> },
          { path: 'following', element: <FollowingPage /> },
          {
            path: 'notifications',
            lazy: async () => ({
              Component: (await import('@/pages/notification-pages'))
                .NotificationCenterPage,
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
          { path: 'settings/profile', element: <ProfileSettingsPage /> },
          { path: 'settings/privacy', element: <PrivacySettingsPage /> },
          { path: 'settings/account', element: <AccountSettingsPage /> },
          { path: 'settings/security', element: <SecurityPage /> },
          { path: 'settings/sessions', element: <SessionsPage /> },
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
            element: <CreatorStudioRoutes />,
            children: [
              { index: true, element: <CreatorStudioPage /> },
              { path: 'profile', element: <CreatorStudioProfilePage /> },
              {
                path: 'analytics',
                lazy: async () => ({
                  Component: (await import('@/pages/creator-analytics-page'))
                    .CreatorAnalyticsPage,
                }),
              },
              { path: 'preview', element: <CreatorStudioPreviewPage /> },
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
              { index: true, element: <AdminOverviewPage /> },
              { path: 'users', element: <AdminUsersPage workspace="admin" /> },
              {
                path: 'users/:userId',
                element: <AdminUserPage workspace="admin" />,
              },
              { path: 'audit-logs', element: <AdminAuditPage /> },
            ],
          },
          {
            path: 'moderation',
            element: <WorkspaceRoutes workspace="moderation" />,
            children: [
              {
                index: true,
                element: <AdminUsersPage workspace="moderation" />,
              },
              {
                path: 'users/:userId',
                element: <AdminUserPage workspace="moderation" />,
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
