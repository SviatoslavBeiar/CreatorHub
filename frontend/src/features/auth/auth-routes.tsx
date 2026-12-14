import { useEffect } from 'react';
import { Navigate, Outlet, useLocation } from 'react-router';

import { AppLayout } from '@/components/app-layout';
import { AuthLayout } from '@/components/auth-layout';
import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { isCheckoutId, isCreatorSlug } from '@/features/billing/billing-api';
import { isRecord } from '@/shared/api/response-values';

import { useAuth } from './auth-context';

function safeCallback(path: unknown) {
  if (
    typeof path !== 'string' ||
    path.length > 200 ||
    !path.startsWith('/') ||
    path.startsWith('//')
  )
    return undefined;
  const url = URL.parse(path, 'https://creatorhub.invalid');
  if (url?.origin !== 'https://creatorhub.invalid') return undefined;
  if (
    url.pathname === '/studio/monetization/return' ||
    url.pathname === '/studio/monetization/refresh' ||
    url.pathname === '/notifications' ||
    url.pathname === '/reports' ||
    url.pathname === '/settings/notifications' ||
    url.pathname === '/settings/payments' ||
    url.pathname === '/settings/memberships' ||
    url.pathname === '/settings/memberships/return'
  )
    return url.pathname;
  const membershipPrefix = '/settings/memberships/';
  if (
    url.pathname.startsWith(membershipPrefix) &&
    isCheckoutId(url.pathname.slice(membershipPrefix.length))
  )
    return url.pathname;
  if (
    url.pathname === '/checkout/success' ||
    url.pathname === '/checkout/cancel'
  ) {
    const checkoutId = url.searchParams.get('checkoutId');
    return isCheckoutId(checkoutId)
      ? `${url.pathname}?checkoutId=${checkoutId}`
      : undefined;
  }
  if (url.pathname.startsWith('/c/') && isCreatorSlug(url.pathname.slice(3)))
    return url.pathname;
  const post = /^\/c\/([a-z0-9-]+)\/posts\/([a-z0-9-]{3,80})$/.exec(
    url.pathname,
  );
  if (post && isCreatorSlug(post[1])) return url.pathname;
  return undefined;
}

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
  const location = useLocation();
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
  if (state.status === 'guest') {
    const callback = safeCallback(location.pathname + location.search);
    return (
      <Navigate
        to="/login"
        replace
        state={callback ? { callback } : undefined}
      />
    );
  }
  return <AuthenticationStatus />;
}

export function GuestRoutes() {
  const { state } = useAuth();
  const location = useLocation();
  if (state.status === 'authenticated') {
    const callback =
      location.pathname === '/login' && isRecord(location.state)
        ? safeCallback(location.state.callback)
        : undefined;
    return <Navigate to={callback ?? '/dashboard'} replace />;
  }
  if (state.status === 'guest') return <Outlet />;
  return <AuthenticationStatus />;
}
