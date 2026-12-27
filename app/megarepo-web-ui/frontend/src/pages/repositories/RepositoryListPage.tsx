import { useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { api } from '../../api/client';
import { useAuth } from '../../auth/AuthContext';
import Button, { LinkButton } from '../../components/Button';
import CopyButton from '../../components/CopyButton';
import DataTable, { type Column } from '../../components/DataTable';
import EmptyState from '../../components/EmptyState';
import { Select } from '../../components/Field';
import FormatBadge from '../../components/FormatBadge';
import ImportPresetDialog from '../../components/ImportPresetDialog';
import Loadable from '../../components/Loadable';
import NexusMigrationDialog from '../../components/NexusMigrationDialog';
import Page, { Card } from '../../components/Page';
import StatusDot from '../../components/StatusDot';
import { useToast } from '../../components/Toast';
import TypeBadge from '../../components/TypeBadge';
import { clientUrl } from '../../lib/clientSetup';
import { downloadText } from '../../lib/downloadText';
import { formatBytes, formatCount } from '../../lib/format';
import { FORMATS, formatLabel, kindOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import type { Repository } from '../../types/api';

const COLUMNS: Column<Repository>[] = [
  { key: 'name', label: 'Name', sortable: true },
  {
    key: 'type',
    label: 'Type',
    sortable: true,
    render: (repository) => <TypeBadge type={repository.type} />,
  },
  {
    key: 'format',
    label: 'Format',
    sortable: true,
    text: (repository) => formatLabel(repository.format),
    render: (repository) => <FormatBadge format={repository.format} />,
  },
  {
    key: 'online',
    label: 'Status',
    sortable: true,
    text: (repository) => (repository.online ? 'online' : 'offline'),
    render: (repository) => (
      <StatusDot status={repository.online ? 'online' : 'offline'} label={repository.online ? 'Online' : 'Offline'} />
    ),
  },
  {
    key: 'componentCount',
    label: 'Components',
    sortable: true,
    sortType: 'number',
    align: 'right',
    render: (repository) => (kindOf(repository) === 'group' ? '–' : repository.componentCount.toLocaleString()),
  },
  {
    key: 'totalSize',
    label: 'Size',
    sortable: true,
    sortType: 'number',
    align: 'right',
    render: (repository) => (kindOf(repository) === 'group' ? '–' : formatBytes(repository.totalSize)),
  },
  {
    key: 'url',
    label: 'Address',
    render: (repository) => {
      const url = clientUrl(window.location.origin, repository);
      return (
        <span className="inline-flex items-center gap-1">
          <code className="font-mono text-xs text-gray-600">{repository.url}</code>
          <CopyButton text={url} what={`address of ${repository.name}`} />
        </span>
      );
    },
  },
];

/**
 * The page itself is open on purpose: `GET /api/v1/repositories` and
 * `POST /api/v1/repositories` are `authenticated()`, because the documented
 * provisioning recipes create repositories with a plain account. The migration,
 * import and export buttons go to `/api/v1/admin/**` and are shown to
 * administrators only. Hiding them is presentation; the server refuses them on
 * its own.
 */
export default function RepositoryListPage() {
  const { showToast } = useToast();
  const { isAdmin } = useAuth();
  const [params, setParams] = useSearchParams();
  const [dialog, setDialog] = useState<'nexus' | 'import' | null>(null);
  const [exporting, setExporting] = useState(false);
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const format = params.get('format') ?? '';
  const type = params.get('type') ?? '';

  const shown = useMemo(
    () =>
      (repositories.data ?? []).filter(
        (repository) => (!format || repository.format === format) && (!type || kindOf(repository) === type),
      ),
    [repositories.data, format, type],
  );

  function setFilter(key: string, value: string) {
    setParams(
      (current) => {
        if (value) current.set(key, value);
        else current.delete(key);
        return current;
      },
      { replace: true },
    );
  }

  async function handleExport() {
    setExporting(true);
    try {
      downloadText('megarepo-repositories.yml', await api.getText('/admin/export-repos'), 'text/yaml');
    } catch {
      showToast('error', 'Failed to export repositories');
    } finally {
      setExporting(false);
    }
  }

  const createButton = (
    <LinkButton to="/admin/repositories/create" variant="primary">
      Create Repository
    </LinkButton>
  );

  return (
    <Page
      title="Repositories"
      description={repositories.data && `${formatCount(repositories.data.length, 'repository', 'repositories')} configured`}
      actions={
        <>
          {isAdmin && (
            <>
              <Button onClick={() => setDialog('nexus')}>Bootstrap from Nexus</Button>
              <Button onClick={() => setDialog('import')}>Import Preset</Button>
              <Button onClick={() => void handleExport()} busy={exporting}>
                Export YAML
              </Button>
            </>
          )}
          {createButton}
        </>
      }
    >
      <Card padded={false}>
        <Loadable source={repositories} what="repositories">
          {(all) => (
            <DataTable
              columns={COLUMNS}
              data={shown}
              keyField="name"
              defaultSortKey="name"
              rowHref={(repository) => `/admin/repositories/${repository.name}`}
              searchPlaceholder="Filter repositories"
              filtered={all.length > 0 && (!!format || !!type)}
              onClearFilters={() => setParams({}, { replace: true })}
              filters={
                <>
                  <Select
                    aria-label="Format"
                    className="w-auto"
                    value={format}
                    onChange={(event) => setFilter('format', event.target.value)}
                  >
                    <option value="">All formats</option>
                    {FORMATS.map((candidate) => (
                      <option key={candidate.value} value={candidate.value}>
                        {candidate.label}
                      </option>
                    ))}
                  </Select>
                  <Select
                    aria-label="Type"
                    className="w-auto"
                    value={type}
                    onChange={(event) => setFilter('type', event.target.value)}
                  >
                    <option value="">All types</option>
                    <option value="hosted">Hosted</option>
                    <option value="proxy">Proxy</option>
                    <option value="group">Group</option>
                  </Select>
                </>
              }
              emptyMessage={
                <EmptyState
                  title="No repositories configured yet"
                  description="A hosted repository stores your own artifacts, a proxy caches those of others, and a group makes several available at one address."
                  action={createButton}
                />
              }
            />
          )}
        </Loadable>
      </Card>

      <NexusMigrationDialog
        open={dialog === 'nexus'}
        onClose={() => setDialog(null)}
        onComplete={() => void repositories.reload()}
      />
      <ImportPresetDialog
        open={dialog === 'import'}
        onClose={() => setDialog(null)}
        onImported={() => void repositories.reload()}
      />
    </Page>
  );
}
