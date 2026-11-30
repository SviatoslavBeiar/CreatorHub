type QueryState = 'loading' | 'error' | 'success';

interface QueryStatusProps {
  readonly state: QueryState;
  readonly messages: Readonly<Record<QueryState, string>>;
}

export function QueryStatus({ state, messages }: QueryStatusProps) {
  return (
    <p role="status" className="font-medium">
      {messages[state]}
    </p>
  );
}
