import { useEffect, useState } from 'react';
import { Link, useLocation } from 'react-router';

import { AuthLayout } from '@/components/auth-layout';
import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  forgotPassword,
  register,
  resendVerification,
  resetPassword,
  verifyEmail,
} from '@/features/auth/auth-api';
import { useAuth } from '@/features/auth/auth-context';
import { AuthForm } from '@/features/auth/auth-form';
import {
  confirmationField,
  emailField,
  messageFor,
  newPasswordField,
} from '@/features/auth/auth-fields';

export function LoginPage() {
  const { state, store } = useAuth();
  return (
    <AuthLayout title="Sign in" description="Welcome back to CreatorHub.">
      {state.status === 'guest' && state.notice && (
        <FeedbackMessage>{state.notice}</FeedbackMessage>
      )}
      <AuthForm
        fields={[
          emailField,
          {
            name: 'password',
            label: 'Password',
            autoComplete: 'current-password',
          },
        ]}
        submitLabel="Sign in"
        onSubmit={({ email, password }) => store.signIn({ email, password })}
      >
        <Link className="text-link" to="/forgot-password">
          Forgot password?
        </Link>
      </AuthForm>
      <p className="auth-footnote">
        New to CreatorHub?{' '}
        <Link className="text-link" to="/register">
          Create an account
        </Link>
      </p>
      <Link className="text-link" to="/verify-email">
        Need a new verification email?
      </Link>
    </AuthLayout>
  );
}

function ResendVerification({ email }: { email?: string }) {
  const [submitted, setSubmitted] = useState(false);
  return submitted ? (
    <FeedbackMessage>
      If the account is awaiting verification, we’ll send a new link.
    </FeedbackMessage>
  ) : (
    <AuthForm
      fields={[emailField]}
      initialEmail={email}
      submitLabel="Resend verification email"
      onSubmit={async ({ email: address }) => {
        await resendVerification(address);
        setSubmitted(true);
      }}
    />
  );
}

export function RegisterPage() {
  const [submittedEmail, setSubmittedEmail] = useState('');
  if (submittedEmail)
    return (
      <AuthLayout
        title="Check your inbox"
        description="If the address can receive a new verification link, we’ll send one. Open the link to verify your email before signing in."
      >
        <ResendVerification email={submittedEmail} />
        <Link className="text-link" to="/login">
          Back to sign in
        </Link>
      </AuthLayout>
    );
  return (
    <AuthLayout
      title="Join CreatorHub"
      description="Create an account to get started."
    >
      <AuthForm
        fields={[
          { name: 'displayName', label: 'Display name', autoComplete: 'name' },
          {
            name: 'username',
            label: 'Username',
            autoComplete: 'username',
            hint: 'Use 3 to 32 letters, numbers, or underscores.',
          },
          emailField,
          { ...newPasswordField, label: 'Password' },
          confirmationField,
        ]}
        submitLabel="Create account"
        onSubmit={async ({
          email,
          username,
          displayName,
          password,
          passwordConfirmation,
        }) => {
          await register({
            email,
            username,
            displayName,
            password,
            passwordConfirmation,
          });
          setSubmittedEmail(email);
        }}
      />
      <p className="auth-footnote">
        Already a member?{' '}
        <Link className="text-link" to="/login">
          Sign in
        </Link>
      </p>
    </AuthLayout>
  );
}

function useEmailLinkToken() {
  const location = useLocation();
  const [token] = useState(
    () => new URLSearchParams(location.hash.slice(1)).get('token') ?? '',
  );
  useEffect(() => {
    if (
      location.hash &&
      new URLSearchParams(location.hash.slice(1)).has('token')
    ) {
      window.history.replaceState(
        window.history.state,
        '',
        location.pathname + location.search,
      );
    }
  }, [location.hash, location.pathname, location.search]);
  return token;
}

export function VerifyEmailPage() {
  const token = useEmailLinkToken();
  const [status, setStatus] = useState<
    'ready' | 'pending' | 'verified' | 'error'
  >('ready');
  const [message, setMessage] = useState('');
  async function verify() {
    setStatus('pending');
    try {
      await verifyEmail(token);
      setStatus('verified');
    } catch (error) {
      setMessage(messageFor(error));
      setStatus('error');
    }
  }
  if (status === 'verified')
    return (
      <AuthLayout
        title="Email verified"
        description="Your account is ready. Sign in to open your dashboard."
      >
        <Link className="button button-primary" to="/login">
          Sign in
        </Link>
      </AuthLayout>
    );
  return (
    <AuthLayout
      title="Verify your email"
      description={
        token
          ? 'Confirm that you want to activate your CreatorHub account.'
          : 'Open the link from your verification email, or request a new link below.'
      }
    >
      {status === 'error' && <FeedbackMessage error>{message}</FeedbackMessage>}
      {token && (
        <Button
          className="button-primary"
          disabled={status === 'pending'}
          onClick={() => void verify()}
        >
          {status === 'pending' ? 'Verifying…' : 'Verify email'}
        </Button>
      )}
      {(!token || status === 'error') && <ResendVerification />}
      <Link className="text-link" to="/login">
        Back to sign in
      </Link>
    </AuthLayout>
  );
}

export function ForgotPasswordPage() {
  const [sent, setSent] = useState(false);
  return (
    <AuthLayout
      title={sent ? 'Check your inbox' : 'Forgot your password?'}
      description={
        sent
          ? 'If an eligible account uses this email address, we’ll send a password reset link.'
          : 'Enter your email address to request a reset link.'
      }
    >
      {!sent && (
        <AuthForm
          fields={[emailField]}
          submitLabel="Send reset link"
          onSubmit={async ({ email }) => {
            await forgotPassword(email);
            setSent(true);
          }}
        />
      )}
      <Link className="text-link" to="/login">
        Back to sign in
      </Link>
    </AuthLayout>
  );
}

export function ResetPasswordPage() {
  const token = useEmailLinkToken();
  const { store } = useAuth();
  const [reset, setReset] = useState(false);
  if (reset)
    return (
      <AuthLayout
        title="Password reset"
        description="Your previous sessions were revoked. Sign in with your new password."
      >
        <Link className="button button-primary" to="/login">
          Sign in
        </Link>
      </AuthLayout>
    );
  return (
    <AuthLayout
      title="Reset password"
      description="Choose a new password for your account."
    >
      {token ? (
        <AuthForm
          fields={[newPasswordField, confirmationField]}
          submitLabel="Reset password"
          onSubmit={async ({ password, passwordConfirmation }) => {
            await resetPassword({ token, password, passwordConfirmation });
            store.clearLocalSession();
            setReset(true);
          }}
        />
      ) : (
        <FeedbackMessage error>
          This link is missing a reset token.
        </FeedbackMessage>
      )}
      <Link className="text-link" to="/forgot-password">
        Request a new reset link
      </Link>
    </AuthLayout>
  );
}
