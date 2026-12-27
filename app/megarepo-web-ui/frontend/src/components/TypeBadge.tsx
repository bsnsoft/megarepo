import Badge from './Badge';

/** Hosted, proxy or group, however the API writes it. Only one colour: the format has them all. */
export default function TypeBadge({ type }: { type: string }) {
  const lower = type.toLowerCase();
  return <Badge>{lower.charAt(0).toUpperCase() + lower.slice(1)}</Badge>;
}
