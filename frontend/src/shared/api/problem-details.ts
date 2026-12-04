export const problemMediaType = 'application/problem+json';

interface ValidationError {
  readonly field: string;
  readonly message: string;
}

export interface ProblemDetails {
  readonly type: string;
  readonly title?: string;
  readonly status?: number;
  readonly detail?: string;
  readonly instance?: string;
  readonly code?: string;
  readonly errors?: readonly ValidationError[];
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly problem?: ProblemDetails,
    readonly retryAfter?: string,
  ) {
    super(`API request failed with HTTP ${status}.`);
    this.name = 'ApiError';
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isValidationError(value: unknown): value is ValidationError {
  return (
    isRecord(value) &&
    typeof value.field === 'string' &&
    typeof value.message === 'string'
  );
}

export function parseProblemDetails(data: unknown): ProblemDetails | undefined {
  if (!isRecord(data)) {
    return undefined;
  }

  const { type, title, status, detail, instance, code, errors } = data;
  return {
    type: typeof type === 'string' ? type : 'about:blank',
    title: typeof title === 'string' ? title : undefined,
    status:
      typeof status === 'number' && Number.isInteger(status)
        ? status
        : undefined,
    detail: typeof detail === 'string' ? detail : undefined,
    instance: typeof instance === 'string' ? instance : undefined,
    code: typeof code === 'string' ? code : undefined,
    errors: Array.isArray(errors)
      ? errors.filter(isValidationError)
      : undefined,
  };
}
