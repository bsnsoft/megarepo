import { formatDateTime, formatRelative } from '../lib/format';
import type { Upstream } from '../types/api';
import StatusDot from './StatusDot';

export default function UpstreamState({ upstream }: { upstream: Upstream }) {
  if (upstream.state === 'UNKNOWN') {
    return <StatusDot status="unknown" label="Not asked since the server was started" />;
  }
  const failing = upstream.state === 'FAILING';
  const at = failing ? upstream.lastFailure : upstream.lastSuccess;
  return (
    <span title={formatDateTime(at)}>
      <StatusDot
        status={failing ? 'offline' : 'online'}
        label={`${failing ? 'Failed' : 'Answered'} ${formatRelative(at)}`}
      />
    </span>
  );
}
