import type { ComponentPropsWithRef } from 'react';

import { cn } from '@/shared/lib/utils';

export function Button({
  className,
  type = 'button',
  ...props
}: ComponentPropsWithRef<'button'>) {
  return <button type={type} className={cn('button', className)} {...props} />;
}
