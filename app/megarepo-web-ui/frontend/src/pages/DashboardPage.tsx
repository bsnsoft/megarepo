import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import Button, { LinkButton } from '../components/Button';
import DataTable from '../components/DataTable';
import EmptyState from '../components/EmptyState';
import Icon, { type IconName } from '../components/Icon';
import Loadable from '../components/Loadable';
import LoadingSpinner from '../components/LoadingSpinner';
import Page, { Card } from '../components/Page';
import SetupCard from '../components/SetupCard';
import { CHECKS, type Problem, type Severity } from '../lib/attention';
import { errorMessage, formatBytes, formatCount, formatRelative } from '../lib/format';
import { kindOf } from '../lib/formats';
import { useLoad } from '../lib/useLoad';
import { useMissingContent } from '../lib/useMissingContent';
import type { BlobStore, Repository } from '../types/api';
import { REPOSITORY_COLUMNS } from './browse/repositoryColumns';

/**
 * An administrator sees first what has to be done. Below, and for everybody else, are the two
 * things people come for: what is in the repositories, and how to use them.
 */
export default function DashboardPage() {
  const { isAdmin } = useAuth();
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const stored = (Array.isArray(repositories.data) ? repositories.data : []).filter(
    (repository) => kindOf(repository) !== 'group',
  );
  const sum = (key: 'componentCount' | 'totalSize') => stored.reduce((total, item) => total + (item[key] ?? 0), 0);

  return (
    <Page
      title="Dashboard"
      description={
        repositories.data &&
        `${formatCount(repositories.data.length, 'repository', 'repositories')} with ${formatCount(sum('componentCount'), 'component')}, ${formatBytes(sum('totalSize'))}`
      }
    >
      <div className="space-y-4">
        {isAdmin && <AttentionCard repositories={repositories.data} />}
        <div className="grid items-start gap-4 xl:grid-cols-2">
          <Card title="Repositories" padded={false}>
            <Loadable source={repositories} what="repositories">
              {(data) => (
                <DataTable
                  columns={REPOSITORY_COLUMNS}
                  data={data}
                  keyField="name"
                  defaultSortKey="name"
                  pageSize={12}
                  rowHref={(repository) => `/browse/${encodeURIComponent(repository.name)}`}
                  searchPlaceholder="Filter by name or format"
                  emptyMessage={
                    <EmptyState
                      title="No repositories yet"
                      description="Create the first one, or start with a preset for Java, Python or everything."
                      action={
                        <LinkButton to="/admin/repositories/create" variant="primary">
                          Create Repository
                        </LinkButton>
                      }
                    />
                  }
                />
              )}
            </Loadable>
          </Card>
          {repositories.data && <SetupCard repositories={repositories.data} />}
        </div>
      </div>
    </Page>
  );
}

interface Outcome {
  subject: string;
  problems: Problem[];
  error: string | null;
}

const RANK: Record<Severity, number> = { danger: 0, warning: 1, info: 2 };

const MARKS: Record<Severity, { icon: IconName; color: string; label: string }> = {
  danger: { icon: 'error', color: 'text-red-700', label: 'Problem' },
  warning: { icon: 'warning', color: 'text-amber-700', label: 'Warning' },
  info: { icon: 'info', color: 'text-blue-700', label: 'Note' },
};

function AttentionCard({ repositories }: { repositories: Repository[] | null }) {
  const [outcomes, setOutcomes] = useState<Outcome[] | null>(null);
  const [checking, setChecking] = useState(false);
  const run = useRef(0);

  const check = useCallback(async () => {
    const own = ++run.current;
    setChecking(true);
    const results = await Promise.all(
      CHECKS.map(async ({ subject, run: ask }): Promise<Outcome> => {
        try {
          return { subject, problems: await ask(), error: null };
        } catch (error) {
          return { subject, problems: [], error: errorMessage(error, 'No answer') };
        }
      }),
    );
    if (own !== run.current) return;
    setOutcomes(results);
    setChecking(false);
  }, []);

  useEffect(() => {
    void check();
    return () => {
      run.current++;
    };
  }, [check]);

  const problems = (outcomes ?? [])
    .flatMap((outcome) => outcome.problems)
    .sort((a, b) => RANK[a.severity] - RANK[b.severity]);
  const failed = (outcomes ?? []).filter((outcome) => outcome.error);
  const fine = (outcomes ?? []).filter((outcome) => !outcome.error && outcome.problems.length === 0);

  return (
    <Card
      title={outcomes && problems.length > 0 ? `Needs attention (${problems.length})` : 'Needs attention'}
      padded={false}
      actions={
        outcomes && (
          <Button size="sm" busy={checking} onClick={() => void check()}>
            Check again
          </Button>
        )
      }
    >
      {!outcomes ? (
        <div className="py-8">
          <LoadingSpinner message="Checking the system" />
        </div>
      ) : (
        <ul className="divide-y divide-gray-100">
          {problems.map((problem) => (
            <ProblemRow key={problem.id} problem={problem} />
          ))}
          {failed.map((outcome) => (
            <ProblemRow
              key={outcome.subject}
              problem={{
                id: outcome.subject,
                severity: 'warning',
                title: `The ${outcome.subject} could not be checked`,
                detail: outcome.error ?? undefined,
              }}
            />
          ))}
          {fine.length > 0 && (
            <li className="flex items-start gap-3 px-4 py-2.5 text-sm text-gray-700">
              <Icon name="success" size={18} className="mt-px text-emerald-700" />
              <span>Nothing to do: {listOf(fine.map((outcome) => outcome.subject))}.</span>
            </li>
          )}
          <StoredFilesRow repositories={repositories} />
        </ul>
      )}
    </Card>
  );
}

function ProblemRow({ problem }: { problem: Omit<Problem, 'action'> & Partial<Pick<Problem, 'action'>> }) {
  const mark = MARKS[problem.severity];
  return (
    <li className="flex flex-wrap items-start gap-x-3 gap-y-1.5 px-4 py-2.5 text-sm">
      <span className="mt-px shrink-0">
        <Icon name={mark.icon} size={18} className={mark.color} />
        <span className="sr-only">{mark.label}: </span>
      </span>
      <div className="min-w-0 flex-1 basis-64">
        <p className="break-words font-medium text-gray-950">{problem.title}</p>
        {problem.detail && <p className="break-words text-gray-600">{problem.detail}</p>}
      </div>
      {problem.action && (
        <Link to={problem.action.to} className="shrink-0 font-medium text-blue-700 hover:underline">
          {problem.action.label}
        </Link>
      )}
    </li>
  );
}

/** Up to here the check takes seconds, and nobody has to ask for it. */
const FILES_CHECKED_UNASKED = 20_000;

/** Whether every file in the database is still in its blob store. */
function StoredFilesRow({ repositories }: { repositories: Repository[] | null }) {
  const { result, progress, error, start } = useMissingContent();
  const started = useRef(false);

  useEffect(() => {
    if (started.current || result || !repositories) return;
    started.current = true;
    const files = repositories
      .filter((repository) => kindOf(repository) !== 'group')
      .reduce((total, repository) => total + (repository.assetCount ?? 0), 0);
    if (files > FILES_CHECKED_UNASKED) return;
    // On S3 every file is a request that costs money, so there it is left to a click.
    void api
      .get<BlobStore[]>('/blobstores')
      .then((stores) => (stores.every((store) => store.type.toLowerCase() === 'file') ? start() : undefined))
      .catch(() => {});
  }, [repositories, result, start]);

  if (!progress && result && result.missing.length > 0) {
    return (
      <ProblemRow
        problem={{
          id: 'missing',
          severity: 'danger',
          title: `The content of ${formatCount(result.missing.length, 'file')} is missing`,
          detail: `Clients get an error for them. ${formatCount(result.checked, 'file')} checked ${formatRelative(result.at)}.`,
          action: { label: 'Show files', to: '/admin/missing-content' },
        }}
      />
    );
  }
  let text = 'Whether all stored files are still on the disk has not been checked yet.';
  if (error) text = `The stored files could not be checked: ${error}`;
  else if (progress) text = `Checking the stored files, ${progress.checked.toLocaleString()} so far.`;
  else if (result) text = `No content is missing: ${formatCount(result.checked, 'file')} checked ${formatRelative(result.at)}.`;
  const done = !!result && !progress && !error;
  return (
    <li className="flex flex-wrap items-start gap-x-3 gap-y-1.5 px-4 py-2.5 text-sm text-gray-700">
      <Icon
        name={done ? 'success' : error ? 'warning' : 'info'}
        size={18}
        className={`mt-px ${done ? 'text-emerald-700' : error ? 'text-amber-700' : 'text-gray-600'}`}
      />
      <span className="min-w-0 flex-1 basis-64">{text}</span>
      {!progress && !done && (
        <Button size="sm" onClick={() => void start()}>
          Check stored files
        </Button>
      )}
      {done && (
        <Link to="/admin/missing-content" className="shrink-0 font-medium text-blue-700 hover:underline">
          Details
        </Link>
      )}
    </li>
  );
}

function listOf(words: string[]): string {
  return words.length < 2 ? (words[0] ?? '') : `${words.slice(0, -1).join(', ')} and ${words[words.length - 1]}`;
}
