export async function fetchHealth(signal: AbortSignal): Promise<'UP'> {
  const response = await fetch('/api/health', {
    headers: { Accept: 'application/json' },
    cache: 'no-store',
    signal: AbortSignal.any([signal, AbortSignal.timeout(5_000)]),
  });

  if (!response.ok) {
    throw new Error(`Health request failed with HTTP ${response.status}.`);
  }

  const data: unknown = await response.json();

  if (
    typeof data === 'object' &&
    data !== null &&
    'status' in data &&
    data.status === 'UP'
  ) {
    return data.status;
  }

  throw new Error('Unexpected health response.');
}
