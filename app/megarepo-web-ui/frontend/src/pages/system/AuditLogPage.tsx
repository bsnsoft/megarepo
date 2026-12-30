import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { api } from '../../api/client';
import Badge, { type BadgeVariant } from '../../components/Badge';
import Button from '../../components/Button';
import DataTable, { type Column } from '../../components/DataTable';
import ErrorState from '../../components/ErrorState';
import { Field, Select, TextInput } from '../../components/Field';
import LoadingSpinner from '../../components/LoadingSpinner';
import Page, { Card } from '../../components/Page';
import PagedFooter from '../../components/PagedFooter';
import { useToast } from '../../components/Toast';
import { downloadText } from '../../lib/downloadText';
import { errorMessage, formatBytes } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import { usePages } from '../../lib/usePages';
import { useQueryFilter } from '../../lib/useQueryFilter';
import type { AuditLogXO, Repository } from '../../types/api';

/** What the server records; see AuditService. */
const ACTIONS: Record<string, { label: string; variant: BadgeVariant }> = {
  DOWNLOAD: { label: 'Download', variant: 'default' },
  HEAD: { label: 'Check without download', variant: 'default' },
  UPLOAD: { label: 'Upload', variant: 'success' },
  DELETE: { label: 'Delete', variant: 'danger' },
  PROXY_FETCH: { label: 'Fetched from upstream', variant: 'info' },
};

/** The export ends there; see AuditController. */
const MOST_EXPORTED = 10_000;

const COLUMNS: Column<AuditLogXO>[] = [
  {
    key: 'timestamp',
    label: 'Time',
    render: (entry) => (
      <time dateTime={entry.timestamp} className="tabular-nums">
        {new Date(entry.timestamp).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'medium' })}
      </time>
    ),
  },
  { key: 'userId', label: 'User', render: (entry) => entry.userId || '–' },
  {
    key: 'action',
    label: 'Action',
    render: (entry) => (
      <Badge variant={ACTIONS[entry.action]?.variant}>{ACTIONS[entry.action]?.label ?? entry.action}</Badge>
    ),
  },
  { key: 'repository', label: 'Repository', render: (entry) => entry.repository || '–' },
  {
    key: 'path',
    label: 'Path',
    wrap: true,
    render: (entry) => <span className="inline-block min-w-48 break-all font-mono text-xs">{entry.path}</span>,
  },
  { key: 'size', label: 'Size', align: 'right', render: (entry) => formatBytes(entry.size) },
  { key: 'ipAddress', label: 'IP address', render: (entry) => entry.ipAddress || '–' },
];

/** The server filters, so that a match is found however far back it is. Its order is the newest first. */
export default function AuditLogPage() {
  const { showToast } = useToast();
  const [params, setParams] = useSearchParams();
  const [userText, setUserText, user] = useQueryFilter('user');
  const [pathText, setPathText, path] = useQueryFilter('path');
  const [exporting, setExporting] = useState(false);
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const action = params.get('action') ?? '';
  const repository = params.get('repository') ?? '';
  const from = params.get('from') ?? '';
  const to = params.get('to') ?? '';

  const query = new URLSearchParams(
    Object.entries({ user, path, action, repository, from: toInstant(from), to: toInstant(to) }).filter(
      ([, value]) => value !== '',
    ),
  ).toString();
  const filtered = query !== '';
  const entries = usePages<AuditLogXO>(`/audit${filtered ? `?${query}` : ''}`);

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

  function clearFilters() {
    setUserText('');
    setPathText('');
    setParams({}, { replace: true });
  }

  async function exportAs(format: 'csv' | 'json') {
    setExporting(true);
    try {
      const text = await api.getText(`/audit/export?format=${format}${filtered ? `&${query}` : ''}`);
      downloadText(`audit-log.${format}`, text, format === 'csv' ? 'text/csv' : 'application/json');
      if ((entries.total ?? 0) > MOST_EXPORTED) {
        showToast(
          'warning',
          `Only the newest ${MOST_EXPORTED.toLocaleString()} entries were exported. Use a time range for the others.`,
        );
      }
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to export audit log'));
    } finally {
      setExporting(false);
    }
  }

  return (
    <Page
      title="Audit Log"
      description="Who has downloaded, uploaded or deleted what. The newest entries come first."
      actions={
        <>
          <Button busy={exporting} onClick={() => void exportAs('csv')}>
            Export CSV
          </Button>
          <Button busy={exporting} onClick={() => void exportAs('json')}>
            Export JSON
          </Button>
        </>
      }
    >
      <Card padded={false}>
        <div className="flex flex-wrap items-end gap-3 border-b border-gray-200 px-3 py-3">
          <Field label="User">
            {(field) => (
              <TextInput
                {...field}
                className="w-36"
                value={userText}
                onChange={(event) => setUserText(event.target.value)}
              />
            )}
          </Field>
          <Field label="Action">
            {(field) => (
              <Select
                {...field}
                className="w-auto"
                value={action}
                onChange={(event) => setFilter('action', event.target.value)}
              >
                <option value="">All actions</option>
                {Object.entries(ACTIONS).map(([value, { label }]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </Select>
            )}
          </Field>
          <Field label="Repository">
            {(field) => (
              <Select
                {...field}
                className="w-auto max-w-52"
                value={repository}
                onChange={(event) => setFilter('repository', event.target.value)}
              >
                <option value="">All repositories</option>
                {/* It may have been deleted, which is a reason to look here. */}
                {repository && !repositories.data?.some((candidate) => candidate.name === repository) && (
                  <option value={repository}>{repository}</option>
                )}
                {[...(repositories.data ?? [])]
                  .sort((a, b) => a.name.localeCompare(b.name))
                  .map((candidate) => (
                    <option key={candidate.name} value={candidate.name}>
                      {candidate.name}
                    </option>
                  ))}
              </Select>
            )}
          </Field>
          <Field label="Path contains">
            {(field) => (
              <TextInput
                {...field}
                className="w-52"
                value={pathText}
                onChange={(event) => setPathText(event.target.value)}
              />
            )}
          </Field>
          <Field label="From">
            {(field) => (
              <TextInput
                {...field}
                type="datetime-local"
                className="w-auto"
                value={from}
                max={to || undefined}
                onChange={(event) => setFilter('from', event.target.value)}
              />
            )}
          </Field>
          <Field label="Until">
            {(field) => (
              <TextInput
                {...field}
                type="datetime-local"
                className="w-auto"
                value={to}
                min={from || undefined}
                onChange={(event) => setFilter('to', event.target.value)}
              />
            )}
          </Field>
          {filtered && <Button onClick={clearFilters}>Clear filters</Button>}
        </div>
        {entries.error ? (
          <ErrorState
            title="Failed to load audit log"
            message={entries.error}
            onRetry={() => void entries.reload()}
          />
        ) : !entries.items ? (
          <div className="py-14">
            <LoadingSpinner message="Loading audit log" />
          </div>
        ) : (
          <div aria-busy={entries.loading} className={entries.loading ? 'opacity-50 transition-opacity' : ''}>
            <DataTable
              columns={COLUMNS}
              data={entries.items}
              keyField="id"
              searchable={false}
              pageSize={Number.MAX_SAFE_INTEGER}
              filtered={filtered}
              onClearFilters={clearFilters}
              emptyMessage="Nothing has been recorded yet."
            />
            <PagedFooter pages={entries} noun="entries" />
          </div>
        )}
      </Card>
    </Page>
  );
}

/** The fields are in local time, the server wants to know the moment. */
function toInstant(local: string): string {
  const date = new Date(local);
  return local && !Number.isNaN(date.getTime()) ? date.toISOString() : '';
}
