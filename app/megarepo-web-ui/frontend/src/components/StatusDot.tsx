interface StatusDotProps {
  status: 'online' | 'offline' | 'unknown';
  label: string;
}

const DOTS = {
  online: 'bg-emerald-600',
  offline: 'bg-red-600',
  // Hollow, so the difference does not depend on the colour.
  unknown: 'border-2 border-gray-400',
};

export default function StatusDot({ status, label }: StatusDotProps) {
  return (
    <span className="inline-flex items-center gap-1.5 text-sm text-gray-700">
      <span className={`inline-block h-2 w-2 shrink-0 rounded-full ${DOTS[status]}`} />
      {label}
    </span>
  );
}
