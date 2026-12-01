import { Link } from 'react-router';

export function AccessDeniedPage() {
  return (
    <div className="page-stack">
      <header className="page-heading">
        <h1>Access denied</h1>
        <p>You do not have permission to open this area.</p>
      </header>
      <div className="button-row">
        <Link className="button button-outline" to="/dashboard">
          Back to dashboard
        </Link>
      </div>
    </div>
  );
}
