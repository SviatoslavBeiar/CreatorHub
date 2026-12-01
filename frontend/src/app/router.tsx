import { createBrowserRouter, type RouteObject } from 'react-router';

import { WorkspaceRoutes } from '@/features/admin/workspace-routes';
import { GuestRoutes, ProtectedRoutes } from '@/features/auth/auth-routes';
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
import { LandingPage } from '@/pages/landing-page';
import { NotFoundPage } from '@/pages/not-found-page';

export const routes: RouteObject[] = [
  {
    path: '/',
    errorElement: <ApplicationErrorPage />,
    children: [
      { index: true, element: <LandingPage /> },
      { path: 'status', element: <HealthPage /> },
      { path: 'verify-email', element: <VerifyEmailPage /> },
      { path: 'reset-password', element: <ResetPasswordPage /> },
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
          { path: 'settings/security', element: <SecurityPage /> },
          { path: 'settings/sessions', element: <SessionsPage /> },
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
