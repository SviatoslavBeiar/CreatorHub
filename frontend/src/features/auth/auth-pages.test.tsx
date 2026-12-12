// @vitest-environment jsdom
import {
  fireEvent,
  cleanup,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { DashboardPage, SessionsPage } from '@/pages/account-pages';
import {
  ForgotPasswordPage,
  LoginPage,
  RegisterPage,
  ResetPasswordPage,
  VerifyEmailPage,
} from '@/pages/auth-pages';
import { ApiError } from '@/shared/api/problem-details';
import * as api from './auth-api';
import type { SignedIn } from './auth-api';
import { AuthProvider } from './auth-provider';
import { GuestRoutes, ProtectedRoutes } from './auth-routes';
import { createAuthStore } from './auth-store';

vi.mock('./auth-api', () => ({
  login: vi.fn(),
  refresh: vi.fn(),
  register: vi.fn().mockResolvedValue(undefined),
  resendVerification: vi.fn().mockResolvedValue(undefined),
  verifyEmail: vi.fn().mockResolvedValue(undefined),
  forgotPassword: vi.fn().mockResolvedValue(undefined),
  resetPassword: vi.fn().mockResolvedValue(undefined),
  sessions: vi.fn(),
  revokeSession: vi.fn(),
}));

const user: SignedIn['user'] = {
  id: 'alice',
  username: 'alice',
  email: 'alice@example.test',
  displayName: 'Alice Lane',
  roles: ['USER'],
  accountStatus: 'ACTIVE',
  emailVerified: true,
  createdAt: '2026-01-01T10:00:00Z',
};
const grant = { accessToken: 'access-token', expiresIn: 900, user };
const password = 'a strong passphrase';

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(api.refresh).mockRejectedValue(new ApiError(401));
  vi.mocked(api.register).mockResolvedValue(undefined);
  vi.mocked(api.forgotPassword).mockResolvedValue(undefined);
  vi.mocked(api.resetPassword).mockResolvedValue(undefined);
  vi.mocked(api.verifyEmail).mockResolvedValue(undefined);
});

afterEach(() => {
  cleanup();
  window.history.replaceState(null, '', '/');
});

function visit(path: string) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const store = createAuthStore(() => client.clear());
  render(
    <StrictMode>
      <QueryClientProvider client={client}>
        <AuthProvider store={store}>
          <MemoryRouter initialEntries={[path]}>
            <Routes>
              <Route element={<GuestRoutes />}>
                <Route path="/login" element={<LoginPage />} />
                <Route path="/register" element={<RegisterPage />} />
                <Route
                  path="/forgot-password"
                  element={<ForgotPasswordPage />}
                />
              </Route>
              <Route path="/verify-email" element={<VerifyEmailPage />} />
              <Route path="/reset-password" element={<ResetPasswordPage />} />
              <Route element={<ProtectedRoutes />}>
                <Route path="/dashboard" element={<DashboardPage />} />
                <Route path="/settings/sessions" element={<SessionsPage />} />
              </Route>
            </Routes>
          </MemoryRouter>
        </AuthProvider>
      </QueryClientProvider>
    </StrictMode>,
  );
}

function fill(label: string, value: string) {
  fireEvent.change(screen.getByLabelText(label, { exact: true }), {
    target: { value },
  });
}

function submit(name: string) {
  fireEvent.click(screen.getByRole('button', { name }));
}

describe('authentication routes and forms', () => {
  it('prevents protected content from rendering and redirects a guest after initialization', async () => {
    let reject!: (error: Error) => void;
    vi.mocked(api.refresh).mockReturnValue(
      new Promise((_resolve, fail) => {
        reject = fail;
      }),
    );
    visit('/dashboard');
    expect(
      screen.getByRole('heading', { name: 'Checking your session' }),
    ).toBeTruthy();
    expect(screen.queryByText(/Welcome,/)).toBeNull();
    expect(api.refresh).toHaveBeenCalledTimes(1);
    reject(new ApiError(401));
    expect(
      await screen.findByRole('heading', { name: 'Sign in' }),
    ).toBeTruthy();
  });

  it('redirects signed-in visitors away from guest-only routes', async () => {
    vi.mocked(api.refresh).mockResolvedValue(grant);
    visit('/login');
    expect(
      await screen.findByRole('heading', { name: 'Welcome, Alice Lane' }),
    ).toBeTruthy();
    expect(
      within(screen.getByRole('main'))
        .getByRole('link', { name: 'My memberships' })
        .getAttribute('href'),
    ).toBe('/settings/memberships');
    expect(screen.queryByRole('heading', { name: 'Sign in' })).toBeNull();
  });

  it('validates sign-in input before submission and displays safe credential errors', async () => {
    vi.mocked(api.login).mockRejectedValue(
      new ApiError(401, { type: 'about:blank', code: 'invalid_credentials' }),
    );
    visit('/login');
    await screen.findByRole('heading', { name: 'Sign in' });
    submit('Sign in');
    expect(screen.getByText('Enter email.')).toBeTruthy();
    expect(api.login).not.toHaveBeenCalled();
    fill('Email', user.email);
    fill('Password', password);
    submit('Sign in');
    expect((await screen.findByRole('alert')).textContent).toContain(
      'Sign-in failed',
    );
    expect(api.login).toHaveBeenCalledWith({ email: user.email, password });
  });

  it('opens the actual account dashboard after submitting sign-in', async () => {
    vi.mocked(api.login).mockResolvedValue(grant);
    visit('/login');
    await screen.findByRole('heading', { name: 'Sign in' });
    fill('Email', user.email);
    fill('Password', password);
    submit('Sign in');
    expect(
      await screen.findByRole('heading', { name: 'Welcome, Alice Lane' }),
    ).toBeTruthy();
    expect(screen.getByText(user.email)).toBeTruthy();
  });

  it('validates username and password confirmation before registering an account', async () => {
    visit('/register');
    await screen.findByRole('heading', { name: 'Join CreatorHub' });
    fill('Display name', user.displayName);
    fill('Username', 'invalid name');
    fill('Email', user.email);
    fill('Password', password);
    fill('Confirm password', 'different password');
    submit('Create account');
    expect(
      screen.getAllByText('Use 3 to 32 letters, numbers, or underscores.'),
    ).toHaveLength(1);
    expect(screen.getByText('The passwords must match.')).toBeTruthy();
    expect(api.register).not.toHaveBeenCalled();
    fill('Username', user.username);
    fill('Confirm password', password);
    submit('Create account');
    expect(
      await screen.findByRole('heading', { name: 'Check your inbox' }),
    ).toBeTruthy();
    expect(api.register).toHaveBeenCalledWith({
      displayName: user.displayName,
      username: user.username,
      email: user.email,
      password,
      passwordConfirmation: password,
    });
  });

  it('scrubs verification fragments and waits for explicit user action', async () => {
    window.history.replaceState(null, '', '/verify-email#token=valid-token');
    visit('/verify-email#token=valid-token');
    await screen.findByRole('heading', { name: 'Verify your email' });
    expect(window.location.hash).toBe('');
    expect(api.verifyEmail).not.toHaveBeenCalled();
    submit('Verify email');
    expect(
      await screen.findByRole('heading', { name: 'Email verified' }),
    ).toBeTruthy();
    expect(api.verifyEmail).toHaveBeenCalledExactlyOnceWith('valid-token');
  });

  it('offers resend on expired verification tokens', async () => {
    vi.mocked(api.verifyEmail).mockRejectedValue(
      new ApiError(400, { type: 'about:blank', code: 'expired_token' }),
    );
    visit('/verify-email#token=expired-token');
    submit('Verify email');
    expect((await screen.findByRole('alert')).textContent).toContain('expired');
    expect(
      screen.getByRole('button', { name: 'Resend verification email' }),
    ).toBeTruthy();
  });

  it('gives a generic confirmation after requesting password recovery', async () => {
    visit('/forgot-password');
    await screen.findByRole('heading', { name: 'Forgot your password?' });
    fill('Email', 'unknown@example.test');
    submit('Send reset link');
    expect(
      await screen.findByRole('heading', { name: 'Check your inbox' }),
    ).toBeTruthy();
    expect(screen.getByText(/If an eligible account/)).toBeTruthy();
    expect(api.forgotPassword).toHaveBeenCalledWith('unknown@example.test');
  });

  it('submits a matching reset password with the email token', async () => {
    visit('/reset-password#token=reset-token');
    fill('New password', password);
    fill('Confirm password', password);
    submit('Reset password');
    expect(
      await screen.findByRole('heading', { name: 'Password reset' }),
    ).toBeTruthy();
    expect(api.resetPassword).toHaveBeenCalledWith({
      token: 'reset-token',
      password,
      passwordConfirmation: password,
    });
  });

  it('loads active sessions and confirms revocation of a separate device', async () => {
    // jsdom does not expose the native modal methods used by Chrome.
    const dialogs = HTMLDialogElement.prototype;
    Object.assign(dialogs, {
      showModal(this: HTMLDialogElement) {
        this.open = true;
      },
      close(this: HTMLDialogElement) {
        this.open = false;
      },
    });
    const now = '2026-01-01T10:00:00Z';
    const expires = '2026-02-01T10:00:00Z';
    const current = {
      id: 'current',
      current: true,
      device: 'This browser',
      createdAt: now,
      expiresAt: expires,
    };
    vi.mocked(api.refresh).mockResolvedValue(grant);
    vi.mocked(api.sessions).mockResolvedValue([
      current,
      { ...current, id: 'device-2', current: false, device: 'Second browser' },
    ]);
    vi.mocked(api.revokeSession).mockImplementation(async () => {
      vi.mocked(api.sessions).mockResolvedValue([current]);
    });
    visit('/settings/sessions');
    expect(await screen.findByText('Current session')).toBeTruthy();
    fireEvent.click(
      screen.getAllByRole('button', { name: 'Revoke session' })[1]!,
    );
    const dialog = screen.getByRole('dialog');
    fireEvent.click(
      within(dialog).getByRole('button', { name: 'Revoke session' }),
    );
    await waitFor(() =>
      expect(api.revokeSession).toHaveBeenCalledWith(
        grant.accessToken,
        'device-2',
      ),
    );
    expect(await screen.findByText('Session revoked.')).toBeTruthy();
    expect(screen.queryByText('Second browser')).toBeNull();
  });
});
