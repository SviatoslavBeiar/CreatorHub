import type { ButtonHTMLAttributes } from 'react';

import { cn } from '@/shared/lib/utils';

export function Button({
  className,
  type = 'button',
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement>) {
  return <button type={type} className={cn('button', className)} {...props} />;
}
