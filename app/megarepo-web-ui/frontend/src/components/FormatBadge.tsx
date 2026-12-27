import { formatLabel } from '../lib/formats';
import Badge, { type BadgeVariant } from './Badge';

const VARIANTS: Record<string, BadgeVariant> = {
  maven2: 'primary',
  npm: 'danger',
  pypi: 'success',
  nuget: 'accent',
  docker: 'info',
};

export default function FormatBadge({ format }: { format: string }) {
  return <Badge variant={VARIANTS[format]}>{formatLabel(format)}</Badge>;
}
