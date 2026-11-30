import { requestJson } from '@/shared/api/http-client';

export async function fetchHealth(signal: AbortSignal): Promise<'UP'> {
  const data = await requestJson('/health', { signal });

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
