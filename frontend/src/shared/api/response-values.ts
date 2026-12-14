export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function isInstant(value: unknown): value is string {
  return typeof value === 'string' && Number.isFinite(Date.parse(value));
}

const uuidPattern = /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i;

export function isUuid(value: unknown): value is string {
  return typeof value === 'string' && uuidPattern.test(value);
}

export function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

export type Page<T> = {
  items: T[];
  page: number;
  size: number;
  total: number;
};

export function readPage<T>(
  value: unknown,
  readItem: (item: unknown) => T,
): Page<T> {
  if (
    !isRecord(value) ||
    !Array.isArray(value.items) ||
    !isCount(value.page) ||
    !isCount(value.size) ||
    value.size === 0 ||
    !isCount(value.total)
  ) {
    throw new Error('Unexpected paginated response.');
  }
  return {
    items: value.items.map(readItem),
    page: value.page,
    size: value.size,
    total: value.total,
  };
}
