import type { ReactNode } from 'react';

import { PublicLayout } from './public-layout';

export function AuthLayout({
  title,
  description,
  children,
}: {
  title: string;
  description?: string;
  children: ReactNode;
}) {
  return (
    <PublicLayout>
      <div className="container auth-area">
        <section className="auth-card" aria-labelledby="auth-heading">
          <h1 id="auth-heading">{title}</h1>
          {description && <p className="muted">{description}</p>}
          {children}
        </section>
      </div>
    </PublicLayout>
  );
}
