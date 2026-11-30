import { useQuery } from '@tanstack/react-query';

import { Card, CardContent, CardHeader } from '@/components/ui/card';
import { fetchHealth } from './health-api';

export function HealthPage() {
  const health = useQuery({
    queryKey: ['health'],
    queryFn: ({ signal }) => fetchHealth(signal),
    retry: false,
    networkMode: 'always',
  });

  let status = 'API reachable';

  if (health.isFetching || health.isPending) {
    status = 'Checking API connection…';
  } else if (health.isError) {
    status = 'API unavailable';
  }

  return (
    <main className="mx-auto flex max-w-xl flex-col gap-8 px-6 py-14 sm:py-24">
      <header className="grid gap-2">
        <h1 className="text-5xl leading-tight font-semibold tracking-tight">
          CreatorHub
        </h1>
        <p className="text-muted-foreground">Creator membership platform</p>
      </header>

      <Card aria-labelledby="health-heading">
        <CardHeader>
          <h2 id="health-heading" className="text-xl font-semibold">
            Service status
          </h2>
          <code className="w-fit rounded bg-muted px-2 py-1 text-sm text-muted-foreground">
            GET /api/health
          </code>
        </CardHeader>
        <CardContent className="flex flex-wrap items-center justify-between gap-4 border-t pt-5">
          <p role="status" className="font-medium">
            {status}
          </p>
          <button
            type="button"
            className="min-h-11 rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground hover:bg-primary/90 focus-visible:outline-2 focus-visible:outline-offset-4 focus-visible:outline-ring disabled:opacity-50"
            disabled={health.isFetching}
            onClick={() => void health.refetch()}
          >
            {health.isError ? 'Retry' : 'Check again'}
          </button>
        </CardContent>
      </Card>
    </main>
  );
}
