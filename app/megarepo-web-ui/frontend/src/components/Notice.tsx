import type { ReactNode } from 'react';
import Icon, { type IconName } from './Icon';

type Tone = 'info' | 'success' | 'warning' | 'danger';

const TONES: Record<Tone, { box: string; icon: IconName; iconColor: string }> = {
  info: { box: 'border-blue-200 bg-blue-50', icon: 'info', iconColor: 'text-blue-700' },
  success: { box: 'border-emerald-200 bg-emerald-50', icon: 'success', iconColor: 'text-emerald-700' },
  warning: { box: 'border-amber-300 bg-amber-50', icon: 'warning', iconColor: 'text-amber-700' },
  danger: { box: 'border-red-200 bg-red-50', icon: 'error', iconColor: 'text-red-700' },
};

/** Stays on the page, unlike a toast. For states, and for errors somebody has to act on. */
export default function Notice({
  tone = 'info',
  title,
  action,
  children,
  className = '',
}: {
  tone?: Tone;
  title?: ReactNode;
  action?: ReactNode;
  children?: ReactNode;
  className?: string;
}) {
  const style = TONES[tone];
  return (
    <div
      role={tone === 'danger' ? 'alert' : 'status'}
      className={`flex flex-wrap items-start gap-x-3 gap-y-2 rounded-lg border px-4 py-3 text-sm text-gray-800 ${style.box} ${className}`}
    >
      <Icon name={style.icon} size={18} className={`mt-0.5 ${style.iconColor}`} />
      <div className="min-w-0 flex-1 basis-60">
        {title && <p className="font-semibold text-gray-900">{title}</p>}
        {children && <div className="break-words">{children}</div>}
      </div>
      {action && <div className="shrink-0">{action}</div>}
    </div>
  );
}
