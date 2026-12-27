import type { ReactNode } from 'react';

export type BadgeVariant = 'default' | 'primary' | 'success' | 'danger' | 'warning' | 'info' | 'accent';

/** Dark text on a light ground: every pair has at least 4.5:1. */
const variantClasses: Record<BadgeVariant, string> = {
  default: 'bg-gray-100 text-gray-700',
  primary: 'bg-blue-50 text-blue-700',
  success: 'bg-emerald-50 text-emerald-800',
  danger: 'bg-red-50 text-red-700',
  warning: 'bg-amber-100 text-amber-900',
  info: 'bg-sky-50 text-sky-800',
  accent: 'bg-violet-50 text-violet-800',
};

export default function Badge({ children, variant = 'default' }: { children: ReactNode; variant?: BadgeVariant }) {
  return (
    <span
      className={`inline-flex items-center whitespace-nowrap rounded-sm px-1.5 py-0.5 text-xs font-medium ${variantClasses[variant]}`}
    >
      {children}
    </span>
  );
}
