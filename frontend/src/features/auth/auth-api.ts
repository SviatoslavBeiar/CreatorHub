import { requestJson } from '@/shared/api/http-client';
import {
  requestMultipartUpload,
  type UploadOptions,
} from '@/shared/api/multipart-upload';
import { ApiError } from '@/shared/api/problem-details';
import { isInstant, isRecord } from '@/shared/api/response-values';

const authPath = '/v1/auth';

export interface Credentials {
  email: string;
  password: string;
}

export interface NewPassword {
  password: string;
  passwordConfirmation: string;
}

export interface Registration extends Credentials, NewPassword {
  displayName: string;
  username: string;
}

export const globalRoles = ['USER', 'CREATOR', 'MODERATOR', 'ADMIN'] as const;
export type GlobalRole = (typeof globalRoles)[number];

export interface Account {
  id: string;
  email: string;
  username: string;
  displayName: string;
  roles: GlobalRole[];
  accountStatus: 'ACTIVE';
  emailVerified: true;
  createdAt: string;
  avatarUrl?: string;
}

export interface SignedIn {
  accessToken: string;
  expiresIn: number;
  user: Account;
}

export interface ActiveSession {
  id: string;
  current: boolean;
  createdAt: string;
  expiresAt: string;
  lastActivityAt?: string;
  device?: string;
}

export function isRole(value: unknown): value is GlobalRole {
  return globalRoles.some((role) => role === value);
}

function readAccount(value: unknown): Account {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.email !== 'string' ||
    typeof value.username !== 'string' ||
    typeof value.displayName !== 'string' ||
    !Array.isArray(value.roles) ||
    !value.roles.every(isRole) ||
    value.accountStatus !== 'ACTIVE' ||
    value.emailVerified !== true ||
    !isInstant(value.createdAt)
  ) {
    throw new Error('Unexpected account response.');
  }
  return {
    id: value.id,
    email: value.email,
    username: value.username,
    displayName: value.displayName,
    roles: value.roles,
    accountStatus: value.accountStatus,
    emailVerified: value.emailVerified,
    createdAt: value.createdAt,
    avatarUrl:
      typeof value.avatarUrl === 'string' ? value.avatarUrl : undefined,
  };
}

function readSignedIn(value: unknown): SignedIn {
  if (
    !isRecord(value) ||
    typeof value.accessToken !== 'string' ||
    !value.accessToken ||
    typeof value.expiresIn !== 'number' ||
    !Number.isFinite(value.expiresIn) ||
    value.expiresIn <= 0
  ) {
    throw new Error('Unexpected sign-in response.');
  }
  return {
    accessToken: value.accessToken,
    expiresIn: value.expiresIn,
    user: readAccount(value.user),
  };
}

function readSession(value: unknown): ActiveSession {
  if (
    !isRecord(value) ||
    typeof value.id !== 'string' ||
    typeof value.current !== 'boolean' ||
    !isInstant(value.createdAt) ||
    !isInstant(value.expiresAt)
  ) {
    throw new Error('Unexpected session response.');
  }
  return {
    id: value.id,
    current: value.current,
    createdAt: value.createdAt,
    expiresAt: value.expiresAt,
    lastActivityAt: isInstant(value.lastActivityAt)
      ? value.lastActivityAt
      : undefined,
    device: typeof value.device === 'string' ? value.device : undefined,
  };
}

let writeQueue: Promise<unknown> = Promise.resolve();

export function withBrowserAuthLock<T>(task: () => Promise<T>): Promise<T> {
  const result = writeQueue.then(() =>
    typeof navigator !== 'undefined' && navigator.locks
      ? navigator.locks.request('creatorhub-auth-cookie', task)
      : task(),
  );
  writeQueue = result.catch(() => undefined);
  return result;
}

async function csrf(): Promise<string> {
  const response = await requestJson(`${authPath}/csrf`);
  if (
    !isRecord(response) ||
    typeof response.token !== 'string' ||
    !response.token
  ) {
    throw new Error('Unexpected CSRF response.');
  }
  return response.token;
}

type WriteOptions = {
  method?: 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  payload?: object;
  token?: string;
};

async function writeHeaders(token?: string) {
  const headers = new Headers({ 'X-XSRF-TOKEN': await csrf() });
  if (token) headers.set('Authorization', `Bearer ${token}`);
  return headers;
}

async function retryInvalidCsrf<T>(send: () => Promise<T>): Promise<T> {
  try {
    return await send();
  } catch (error) {
    if (
      error instanceof ApiError &&
      error.status === 403 &&
      error.problem?.code === 'csrf_invalid'
    ) {
      return send();
    }
    throw error;
  }
}

function write(path: `/${string}`, options?: WriteOptions) {
  return writeWithCsrf(`${authPath}${path}`, options);
}

export async function writeWithCsrf(
  path: `/${string}`,
  { method = 'POST', payload, token }: WriteOptions = {},
): Promise<unknown> {
  const send = async () => {
    const headers = await writeHeaders(token);
    let body: BodyInit | undefined;
    if (payload instanceof FormData) {
      body = payload;
    } else if (payload) {
      headers.set('Content-Type', 'application/json');
      body = JSON.stringify(payload);
    }
    return requestJson(path, {
      method,
      headers,
      body,
    });
  };
  return withBrowserAuthLock(() => retryInvalidCsrf(send));
}

export async function uploadWithCsrf(
  path: `/${string}`,
  data: FormData,
  token: string,
  options: UploadOptions,
): Promise<unknown> {
  return retryInvalidCsrf(async () => {
    // Protect the CSRF handshake and dispatch without blocking logout for the upload duration.
    const { pending } = await withBrowserAuthLock(async () => {
      options.signal.throwIfAborted();
      const headers = await writeHeaders(token);
      const pending = requestMultipartUpload(path, data, headers, options);
      void pending.catch(() => undefined);
      return { pending };
    });
    return pending;
  });
}

export async function register(payload: Registration) {
  await write('/register', { payload });
}

export async function resendVerification(email: string) {
  await write('/resend-verification', { payload: { email } });
}

export async function verifyEmail(token: string) {
  await write('/verify-email', { payload: { token } });
}

export async function login(payload: Credentials): Promise<SignedIn> {
  return readSignedIn(await write('/login', { payload }));
}

export async function refresh(): Promise<SignedIn> {
  try {
    return readSignedIn(await write('/refresh'));
  } catch (error) {
    if (
      error instanceof ApiError &&
      error.status === 409 &&
      error.problem?.code === 'refresh_in_progress'
    ) {
      await new Promise((resolve) => setTimeout(resolve, 220));
      return readSignedIn(await write('/refresh'));
    }
    throw error;
  }
}

export async function logout() {
  await write('/logout');
}

export async function forgotPassword(email: string) {
  await write('/forgot-password', { payload: { email } });
}

export async function resetPassword(payload: NewPassword & { token: string }) {
  await write('/reset-password', { payload });
}

export async function changePassword(
  token: string,
  payload: NewPassword & { currentPassword: string },
) {
  await write('/change-password', { token, payload });
}

export async function logoutAll(token: string) {
  await write('/logout-all', { token });
}

export async function me(token: string): Promise<Account> {
  return readAccount(
    await requestJson(`${authPath}/me`, {
      headers: { Authorization: `Bearer ${token}` },
    }),
  );
}

export async function sessions(
  token: string,
  signal?: AbortSignal,
): Promise<ActiveSession[]> {
  const value = await requestJson(`${authPath}/sessions`, {
    headers: { Authorization: `Bearer ${token}` },
    signal,
  });
  if (!Array.isArray(value)) throw new Error('Unexpected sessions response.');
  return value.map(readSession);
}

export async function revokeSession(token: string, sessionId: string) {
  await write(`/sessions/${encodeURIComponent(sessionId)}`, {
    method: 'DELETE',
    token,
  });
}
