import { useQuery } from '@tanstack/react-query';
import { Navigate, Outlet, useLocation } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { useAuth } from '@/features/auth/auth-context';
import {
  canAccessWorkspace,
  type Workspace,
} from '@/features/auth/workspace-access';
import { AccessDeniedPage } from '@/pages/access-denied-page';
import { ApiError } from '@/shared/api/problem-details';

export function WorkspaceRoutes({ workspace }: { workspace: Workspace }) {
  const { state, store } = useAuth();
  const location = useLocation();
  const allowed = canAccessWorkspace(state, workspace);
  const identity = useQuery({
    queryKey: [
      'workspace-access',
      workspace,
      state.status === 'authenticated' ? state.user.id : null,
      location.pathname,
    ],
    queryFn: async () => {
      try {
        return await store.reconcile();
      } catch (error) {
        if (error instanceof ApiError && error.status === 403) {
          store.denyWorkspace(workspace);
        }
        throw error;
      }
    },
    enabled: allowed,
    gcTime: 0,
    refetchOnWindowFocus: 'always',
  });

  if (state.status === 'guest') return <Navigate to="/login" replace />;
  if (!allowed) return <AccessDeniedPage />;
  if (identity.isError) {
    if (identity.error instanceof ApiError && identity.error.status === 403) {
      return <AccessDeniedPage />;
    }
    return (
      <section className="surface" aria-label="Workspace access">
        <FeedbackMessage error>
          Could not verify workspace access.
        </FeedbackMessage>
        <Button
          className="button-outline justify-self-start"
          onClick={() => void identity.refetch()}
        >
          Try again
        </Button>
      </section>
    );
  }
  if (!identity.isSuccess) {
    return (
      <section className="surface" aria-label="Workspace access">
        <FeedbackMessage>Checking workspace access…</FeedbackMessage>
      </section>
    );
  }
  return <Outlet />;
}
