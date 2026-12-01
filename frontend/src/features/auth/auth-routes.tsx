import { useEffect } from 'react';
import { Navigate, Outlet } from 'react-router';

import { AppLayout } from '@/components/app-layout';
import { AuthLayout } from '@/components/auth-layout';
import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';

import { useAuth } from './auth-context';

function AuthenticationStatus() {
  const { state, store } = useAuth();
  return state.status === 'unavailable' ? (
    <AuthLayout title="Could not connect">
      <FeedbackMessage error>
        We could not check your session. Try again to continue.
      </FeedbackMessage>
      <Button className="button-primary" onClick={store.restore}>
        Try again
      </Button>
    </AuthLayout>
  ) : (
    <AuthLayout title="Checking your session">
      <FeedbackMessage>Checking sign-in status…</FeedbackMessage>
    </AuthLayout>
  );
}

export function ProtectedRoutes() {
  const { state, store } = useAuth();
  const userId = state.status === 'authenticated' ? state.user.id : undefined;

  useEffect(() => {
    if (!userId) return;
    const recheck = () => {
      if (document.visibilityState === 'visible') {
        void store.reconcile().catch(() => undefined);
      }
    };
    const interval = window.setInterval(recheck, 30_000);
    window.addEventListener('focus', recheck);
    document.addEventListener('visibilitychange', recheck);
    return () => {
      window.clearInterval(interval);
      window.removeEventListener('focus', recheck);
      document.removeEventListener('visibilitychange', recheck);
    };
  }, [store, userId]);

  if (state.status === 'authenticated')
    return <AppLayout key={state.user.id} user={state.user} />;
  if (state.status === 'guest') return <Navigate to="/login" replace />;
  return <AuthenticationStatus />;
}

export function GuestRoutes() {
  const { state } = useAuth();
  if (state.status === 'authenticated')
    return <Navigate to="/dashboard" replace />;
  if (state.status === 'guest') return <Outlet />;
  return <AuthenticationStatus />;
}
