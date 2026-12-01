import { useId, useState, type FormEvent, type ReactNode } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import { ApiError } from '@/shared/api/problem-details';

import { messageFor, type Field, type FieldName } from './auth-fields';

type Values = Record<FieldName, string>;
type FieldErrors = Partial<Record<FieldName, string>>;

const names: FieldName[] = [
  'email',
  'username',
  'displayName',
  'password',
  'passwordConfirmation',
  'currentPassword',
];

function AuthField({
  field,
  error,
  disabled,
  initialEmail,
}: {
  field: Field;
  error?: string;
  disabled: boolean;
  initialEmail?: string;
}) {
  const id = useId();
  const [visible, setVisible] = useState(false);
  const password = field.autoComplete.endsWith('password');
  const type =
    password && !visible
      ? 'password'
      : field.name === 'email'
        ? 'email'
        : 'text';
  return (
    <div className="field">
      <label htmlFor={id}>{field.label}</label>
      <div className="field-input">
        <input
          id={id}
          name={field.name}
          type={type}
          autoComplete={field.autoComplete}
          autoCapitalize={
            field.name === 'username' || field.name === 'email'
              ? 'none'
              : undefined
          }
          spellCheck={!password}
          defaultValue={field.name === 'email' ? initialEmail : undefined}
          aria-required="true"
          aria-invalid={Boolean(error)}
          disabled={disabled}
          aria-describedby={
            error ? `${id}-error` : field.hint ? `${id}-hint` : undefined
          }
        />
        {password && (
          <button
            className="password-toggle"
            type="button"
            aria-controls={id}
            aria-pressed={visible}
            onClick={() => setVisible((previous) => !previous)}
          >
            {visible ? 'Hide' : 'Show'}
          </button>
        )}
      </div>
      {error ? (
        <p className="field-error" id={`${id}-error`}>
          {error}
        </p>
      ) : (
        field.hint && (
          <p className="field-hint" id={`${id}-hint`}>
            {field.hint}
          </p>
        )
      )}
    </div>
  );
}

function validate(values: Values, fields: Field[]): FieldErrors {
  const errors: FieldErrors = {};
  for (const { name, label, autoComplete } of fields) {
    const value = values[name];
    if (!value) {
      errors[name] = `Enter ${label.toLowerCase()}.`;
    } else if (
      name === 'email' &&
      (value.length > 254 || !/^[^\s@]+@[^\s@]+$/.test(value))
    ) {
      errors[name] = 'Enter a valid email address.';
    } else if (name === 'username' && !/^[a-zA-Z0-9_]{3,32}$/.test(value)) {
      errors[name] = 'Use 3 to 32 letters, numbers, or underscores.';
    } else if (name === 'displayName' && [...value].length > 100) {
      errors[name] = 'Use 100 characters or fewer.';
    } else if (
      name === 'password' &&
      autoComplete === 'new-password' &&
      ([...value].length < 12 || [...value].length > 128)
    ) {
      errors[name] = 'Use 12 to 128 characters.';
    } else if (name === 'passwordConfirmation' && value !== values.password) {
      errors[name] = 'The passwords must match.';
    }
  }
  return errors;
}

export function AuthForm({
  fields,
  submitLabel,
  onSubmit,
  initialEmail,
  children,
}: {
  fields: Field[];
  submitLabel: string;
  onSubmit: (values: Values) => Promise<void>;
  initialEmail?: string;
  children?: ReactNode;
}) {
  const [errors, setErrors] = useState<FieldErrors>({});
  const [problem, setProblem] = useState('');
  const [submitting, setSubmitting] = useState(false);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;
    const form = event.currentTarget;
    const data = new FormData(form);
    const values: Values = {
      email: '',
      username: '',
      displayName: '',
      password: '',
      passwordConfirmation: '',
      currentPassword: '',
    };
    for (const { name, autoComplete } of fields) {
      const value = data.get(name);
      if (typeof value === 'string')
        values[name] = autoComplete.endsWith('password') ? value : value.trim();
    }
    const invalid = validate(values, fields);
    setErrors(invalid);
    setProblem('');
    const invalidField = fields.find(({ name }) => invalid[name]);
    if (invalidField) {
      (
        form.elements.namedItem(invalidField.name) as HTMLInputElement | null
      )?.focus();
      return;
    }
    setSubmitting(true);
    try {
      await onSubmit(values);
      form.reset();
    } catch (error) {
      if (error instanceof ApiError && error.problem?.errors) {
        const fieldsWithError: FieldErrors = {};
        for (const issue of error.problem.errors) {
          const field = names.find((name) => name === issue.field);
          if (field) fieldsWithError[field] = issue.message;
        }
        setErrors(fieldsWithError);
      }
      setProblem(messageFor(error));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <form
      className="auth-form"
      noValidate
      onSubmit={(event) => void submit(event)}
      aria-busy={submitting}
    >
      {problem && <FeedbackMessage error>{problem}</FeedbackMessage>}
      {fields.map((field) => (
        <AuthField
          key={field.name}
          field={field}
          error={errors[field.name]}
          disabled={submitting}
          initialEmail={initialEmail}
        />
      ))}
      {children}
      <Button className="button-primary" type="submit" disabled={submitting}>
        {submitting ? 'Please wait…' : submitLabel}
      </Button>
    </form>
  );
}
