import { Link } from 'react-router';

export function NotFoundPage() {
  return (
    <main className="mx-auto max-w-lg px-6 py-24">
      <h1 className="text-3xl font-semibold">Page missing</h1>
      <Link className="mt-4 inline-block text-primary underline" to="/">
        Return to CreatorHub
      </Link>
    </main>
  );
}
