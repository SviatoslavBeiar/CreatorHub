import { createBrowserRouter } from 'react-router';

import { ApplicationErrorPage } from '@/pages/application-error-page';
import { HealthPage } from '@/pages/health-page';
import { NotFoundPage } from '@/pages/not-found-page';

export const router = createBrowserRouter([
  {
    path: '/',
    errorElement: <ApplicationErrorPage />,
    children: [
      { index: true, element: <HealthPage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]);
