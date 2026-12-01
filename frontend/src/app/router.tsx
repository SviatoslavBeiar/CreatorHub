import { createBrowserRouter } from 'react-router';

import { GuestRoutes, ProtectedRoutes } from '@/features/auth/auth-routes';
import {
  DashboardPage,
  SecurityPage,
  SessionsPage,
} from '@/pages/account-pages';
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

export const router = createBrowserRouter([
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
        ],
      },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]);
