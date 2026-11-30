export function ApplicationErrorPage() {
  return (
    <main className="mx-auto max-w-lg px-6 py-24">
      <h1 className="text-3xl font-semibold">Something went wrong</h1>
      <p className="mt-4">CreatorHub could not display this page.</p>
      <a className="mt-4 inline-block text-primary underline" href="/">
        Reload CreatorHub
      </a>
    </main>
  );
}
