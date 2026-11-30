import { useQuery } from '@tanstack/react-query';

import { fetchHealth } from './health-api';

export function useHealthQuery() {
  return useQuery({
    queryKey: ['health'],
    queryFn: ({ signal }) => fetchHealth(signal),
    networkMode: 'always',
  });
}
