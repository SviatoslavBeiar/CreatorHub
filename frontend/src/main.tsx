import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter, Link, Route, Routes } from 'react-router';

import { HealthPage } from '@/features/health/health-page';
import './index.css';

const queryClient = new QueryClient();
const root = document.getElementById('root');

if (!root) {
  throw new Error('Application root element is missing.');
}

createRoot(root).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <Routes>
          <Route path="/" element={<HealthPage />} />
          <Route
            path="*"
            element={
              <main className="mx-auto max-w-lg px-6 py-24">
                <h1 className="text-3xl font-semibold">Page missing</h1>
                <Link
                  className="mt-4 inline-block text-primary underline"
                  to="/"
                >
                  Return to CreatorHub
                </Link>
              </main>
            }
          />
        </Routes>
      </BrowserRouter>
    </QueryClientProvider>
  </StrictMode>,
);
