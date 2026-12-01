import { ApiError } from '@/shared/api/problem-details';

export type FieldName =
  | 'email'
  | 'username'
  | 'displayName'
  | 'password'
  | 'passwordConfirmation'
  | 'currentPassword';
export type Field = {
  name: FieldName;
  label: string;
  autoComplete: string;
  hint?: string;
};
export const emailField: Field = {
  name: 'email',
  label: 'Email',
  autoComplete: 'email',
};
export const currentPasswordField: Field = {
  name: 'currentPassword',
  label: 'Current password',
  autoComplete: 'current-password',
};
export const newPasswordField: Field = {
  name: 'password',
  label: 'New password',
  autoComplete: 'new-password',
  hint: 'Use 12 to 128 characters. Passphrases and generated passwords are welcome.',
};
export const confirmationField: Field = {
  name: 'passwordConfirmation',
  label: 'Confirm password',
  autoComplete: 'new-password',
};

export function messageFor(error: unknown): string {
  if (!(error instanceof ApiError))
    return 'We could not reach CreatorHub. Try again.';
  if (error.status === 429)
    return 'Too many attempts. Wait a little and try again.';
  switch (error.problem?.code) {
    case 'invalid_credentials':
      return 'Sign-in failed. Check your email and password, and make sure you have verified your email.';
    case 'invalid_current_password':
      return 'Your current password did not match.';
    case 'username_unavailable':
      return 'This username is already taken.';
    case 'expired_token':
      return 'This link has expired. Request a new one.';
    case 'invalid_token':
      return 'This link is invalid or has already been used.';
    case 'csrf_invalid':
      return 'This form expired. Reload the page and try again.';
    case 'invalid_session':
      return 'Your session expired. Sign in again.';
    case 'validation_failed':
      return 'Check the highlighted fields and try again.';
  }
  if (error.status === 401)
    return 'Your credentials or session could not be verified.';
  if (error.status === 403)
    return 'CreatorHub could not authorize this request.';
  return 'We could not complete the request. Try again.';
}
