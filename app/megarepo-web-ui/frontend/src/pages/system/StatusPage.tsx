import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import { useAuth } from '../../auth/AuthContext';
import Badge from '../../components/Badge';
import Button from '../../components/Button';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card, Fact, Facts } from '../../components/Page';
import UpstreamState from '../../components/UpstreamState';
import { formatBytes } from '../../lib/format';
import { fetchHealth, type HealthComponent } from '../../lib/health';
import { useLoad } from '../../lib/useLoad';
import type { StatusCheck, Upstream } from '../../types/api';

const COMPONENTS: Record<string, string> = {
  db: 'Database',
  blobStore: 'Blob stores',
  diskSpace: 'Disk of the application',
  megaRepoDiskSpace: 'Disk of the data directory',
  ssl: 'TLS certificates of the server',
};

/** Open to every account, so that whoever has a failing build can see whether it is the server. */
export default function StatusPage() {
  const { isAdmin } = useAuth();
  const status = useLoad(() => api.get<StatusCheck>('/status/check'), []);
  const health = useLoad(async () => ({ report: await fetchHealth() }), []);
  const upstreams = useLoad(
    () => (isAdmin ? api.get<Upstream[]>('/admin/upstreams') : Promise.resolve<Upstream[]>([])),
    [isAdmin],
  );

  function reload() {
    void status.reload();
    void health.reload();
    void upstreams.reload();
  }

  return (
    <Page
      narrow
      title="System Status"
      description="Whether the server and what it depends on work."
      actions={<Button onClick={reload}>Check again</Button>}
    >
      <div className="space-y-4">
        <Card title="Server">
          <Loadable source={status} what="the system status">
            {(data) => (
              <Facts>
                <Fact label="State">
                  <StateBadge status={health.data?.report?.status ?? data.status} />
                </Fact>
                <Fact label="Version">{data.version ?? 'Unknown'}</Fact>
                <Fact label="Address">{window.location.origin}</Fact>
              </Facts>
            )}
          </Loadable>
        </Card>

        {isAdmin && (
          <Card title="Components" padded={false}>
            <Loadable source={health} what="the health check">
              {({ report }) =>
                report?.components ? (
                  <table className="w-full text-sm">
                    <tbody>
                      {Object.entries(report.components)
                        // Liveness, readiness and ping are questions of Kubernetes, not parts of the system.
                        .filter(([name, component]) => name in COMPONENTS || component.status !== 'UP')
                        .map(([name, component]) => (
                          <tr key={name} className="border-b border-gray-100 last:border-b-0">
                            <th scope="row" className="px-4 py-2 text-left font-medium text-gray-900">
                              {COMPONENTS[name] ?? name}
                            </th>
                            <td className="px-4 py-2 text-gray-700">{detailOf(component)}</td>
                            <td className="px-4 py-2 text-right">
                              <StateBadge status={component.status} />
                            </td>
                          </tr>
                        ))}
                    </tbody>
                  </table>
                ) : (
                  <div className="p-4">
                    <Notice>
                      The details are not available here, probably because a proxy in front of MegaRepo does not pass on
                      /actuator/health.
                    </Notice>
                  </div>
                )
              }
            </Loadable>
          </Card>
        )}

        {isAdmin && (
          <Card
            title="Upstreams"
            description="What came of the last request to each. A check on the page of the repository asks again."
            padded={false}
          >
            <Loadable source={upstreams} what="the upstreams">
              {(data) =>
                data.length === 0 ? (
                  <p className="p-4 text-sm text-gray-700">There are no proxy repositories.</p>
                ) : (
                  <ul className="divide-y divide-gray-100">
                    {[...data]
                      .sort(
                        (a, b) =>
                          Number(b.state === 'FAILING') - Number(a.state === 'FAILING') ||
                          a.repository.localeCompare(b.repository),
                      )
                      .map((upstream) => (
                        <li
                          key={upstream.repository}
                          className="grid gap-x-4 px-4 py-2 text-sm sm:grid-cols-[minmax(0,1fr)_minmax(0,1.4fr)]"
                        >
                          <span className="min-w-0">
                            <Link
                              to={`/admin/repositories/${upstream.repository}`}
                              className="font-medium text-blue-700 hover:underline"
                            >
                              {upstream.repository}
                            </Link>
                            <span className="block break-all text-xs text-gray-600">{upstream.remoteUrl}</span>
                          </span>
                          <span className="min-w-0 text-gray-700">
                            {upstream.online ? <UpstreamState upstream={upstream} /> : 'Repository is offline'}
                            {upstream.problem && <span className="block break-words text-xs">It {upstream.problem}.</span>}
                          </span>
                        </li>
                      ))}
                  </ul>
                )
              }
            </Loadable>
          </Card>
        )}
      </div>
    </Page>
  );
}

function StateBadge({ status }: { status: string }) {
  const up = status === 'UP';
  return <Badge variant={up ? 'success' : 'danger'}>{up ? 'OK' : status === 'DOWN' ? 'Down' : status}</Badge>;
}

/** The one detail that helps. Directories are left out: they are nobody's business but the administrator's. */
function detailOf(component: HealthComponent): string {
  const details = component.details ?? {};
  if (typeof details.error === 'string') return details.error;
  const total = details.total ?? details.totalBytes;
  const free = details.free ?? details.usableBytes;
  if (typeof total === 'number' && typeof free === 'number') {
    return `${formatBytes(free)} free of ${formatBytes(total)}`;
  }
  return typeof details.database === 'string' ? details.database : '';
}
