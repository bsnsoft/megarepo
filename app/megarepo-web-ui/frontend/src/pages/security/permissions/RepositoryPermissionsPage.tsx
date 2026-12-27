import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../../api/client';
import ConfirmDialog from '../../../components/ConfirmDialog';
import ErrorState from '../../../components/ErrorState';
import LoadingSpinner from '../../../components/LoadingSpinner';
import { useToast } from '../../../components/Toast';
import type {
  RepositoryPermissionLoss,
  RepositoryPermissionPreview,
  RepositoryPermissionSettings,
} from '../../../types/api';

const ACTIVITY: Record<RepositoryPermissionLoss['permission'], string> = {
  read: 'Downloaded',
  add: 'Published',
  edit: 'Published',
  delete: 'Deleted',
};

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString();
}

function count(n: number, noun: string): string {
  return `${n} ${noun}${n === 1 ? '' : 's'}`;
}

function PreviewTable({ losses }: { losses: RepositoryPermissionLoss[] }) {
  const head = 'text-left px-4 py-2.5 text-xs font-semibold text-gray-600 bg-gray-50 border-b border-gray-200';
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-sm">
        <thead>
          <tr>
            <th scope="col" className={head}>Account</th>
            <th scope="col" className={head}>Repository</th>
            <th scope="col" className={head}>What it did</th>
            <th scope="col" className={`${head} text-right`}>Requests</th>
            <th scope="col" className={head}>Last time</th>
            <th scope="col" className={head}>Missing permission</th>
          </tr>
        </thead>
        <tbody>
          {losses.map((loss) => (
            <tr
              key={`${loss.guest}/${loss.userId}/${loss.repository}/${loss.permission}`}
              className="border-b border-gray-100 last:border-b-0"
            >
              <td className="px-4 py-2.5 font-medium text-gray-900">
                {loss.guest ? 'Anonymous access' : loss.userId}
              </td>
              <td className="px-4 py-2.5 text-gray-700">{loss.repository}</td>
              <td className="px-4 py-2.5 text-gray-700">{ACTIVITY[loss.permission]}</td>
              <td className="px-4 py-2.5 text-gray-700 text-right tabular-nums">{loss.requests.toLocaleString()}</td>
              <td className="px-4 py-2.5 text-gray-700 whitespace-nowrap">{formatTime(loss.lastAt)}</td>
              <td className="px-4 py-2.5 text-gray-700">
                {loss.permission}
                {!loss.certain && (loss.permission === 'edit' ? ' (only to replace)' : ' (for some clients)')}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** The switch for permissions per repository, next to what turning it on would change. */
export default function RepositoryPermissionsPage() {
  const { showToast } = useToast();
  const [settings, setSettings] = useState<RepositoryPermissionSettings | null>(null);
  const [preview, setPreview] = useState<RepositoryPermissionPreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    setError(null);
    setSettings(null);
    setPreview(null);
    try {
      const current = await api.get<RepositoryPermissionSettings>('/security/repository-permissions');
      setSettings(current);
      if (!current.enforced) {
        setPreview(await api.get<RepositoryPermissionPreview>('/security/repository-permissions/preview'));
      }
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : 'The settings could not be loaded.');
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function turn(enforced: boolean) {
    setConfirming(false);
    setSaving(true);
    try {
      await api.put('/security/repository-permissions', { enforced });
      showToast('success', enforced ? 'Repository permissions are enforced' : 'Repository permissions are turned off');
      await load();
    } catch (err: unknown) {
      showToast('error', err instanceof Error ? err.message : 'The setting could not be saved');
    } finally {
      setSaving(false);
    }
  }

  const losers = new Set(preview?.losses.filter((loss) => loss.certain).map((loss) => loss.userId)).size;

  return (
    <div className="p-6 sm:p-8 max-w-7xl">
      <h1 className="text-2xl font-semibold text-gray-950">Repository Permissions</h1>
      <p className="text-sm text-gray-600 mt-1 mb-6">Whether roles decide who may use which repository</p>

      {error && <ErrorState title="Failed to load repository permissions" message={error} onRetry={() => void load()} />}
      {!error && !settings && <LoadingSpinner message="Loading repository permissions..." />}

      {settings && (
        <section
          aria-labelledby="permission-state"
          className="bg-white rounded-lg border border-gray-200 p-6 flex items-start justify-between gap-6"
        >
          <div>
            <h2 id="permission-state" className="text-base font-semibold text-gray-900">
              {settings.enforced ? 'Enforced' : 'Not enforced'}
            </h2>
            <p className="text-sm text-gray-700 mt-1">
              {settings.enforced
                ? 'An account can use a repository only if one of its roles allows it.'
                : 'Every account can read, publish and delete in every repository, whatever its roles say.'}
            </p>
            {settings.updatedBy && (
              <p className="text-xs text-gray-600 mt-2">
                Changed by {settings.updatedBy}, {formatTime(settings.updatedAt)}
              </p>
            )}
          </div>
          {(settings.enforced || preview) && (
            <button
              type="button"
              disabled={saving}
              onClick={() => (settings.enforced || losers > 0 ? setConfirming(true) : void turn(true))}
              className={
                settings.enforced
                  ? 'shrink-0 px-4 py-2 bg-white border border-gray-300 text-red-700 hover:bg-red-50 text-sm font-medium rounded-md transition-colors disabled:opacity-50'
                  : 'shrink-0 px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white text-sm font-medium rounded-md transition-colors disabled:opacity-50'
              }
            >
              {saving ? 'Saving...' : settings.enforced ? 'Turn permissions off' : 'Turn permissions on'}
            </button>
          )}
        </section>
      )}

      {settings && !settings.enforced && (
        <section aria-labelledby="permission-preview" className="mt-6">
          <h2 id="permission-preview" className="text-base font-semibold text-gray-900">
            Who would lose access
          </h2>
          <p className="text-sm text-gray-700 mt-1 mb-3">
            What accounts did in the last 30 days that their roles do not allow. Give them a role that does under{' '}
            <Link to="/admin/users" className="text-blue-700 underline">Users</Link>, or change the role under{' '}
            <Link to="/admin/roles" className="text-blue-700 underline">Roles</Link>.
          </p>
          {!preview && <LoadingSpinner message="Reading the audit log..." />}
          {preview && (
            <>
              {preview.coveredSince && (
                <p role="status" className="text-sm text-amber-900 bg-amber-50 border border-amber-300 rounded-md px-4 py-2.5 mb-3">
                  The audit log only goes back to {formatTime(preview.coveredSince)}. Accounts that have not been
                  active since then are missing here.
                </p>
              )}
              <div className="bg-white rounded-lg border border-gray-200 overflow-hidden">
                {preview.losses.length > 0 ? (
                  <PreviewTable losses={preview.losses} />
                ) : (
                  <p className="p-6 text-sm text-gray-700">
                    Nobody. Everything that was downloaded, published or deleted is allowed by a role.
                  </p>
                )}
              </div>
              <p className="text-xs text-gray-600 mt-2">
                The audit log does not contain who creates or changes repositories. Accounts that do need the role{' '}
                <code className="font-mono">nx-repository-manager</code>.
              </p>
            </>
          )}
        </section>
      )}

      {/*
        Confirmation: without it, builds of the accounts in the table stop at once, or every
        account may delete everything at once. Both are one click away from being noticed late.
      */}
      <ConfirmDialog
        open={confirming}
        title={settings?.enforced ? 'Turn repository permissions off?' : 'Turn repository permissions on?'}
        message={
          settings?.enforced
            ? 'Every account will be able to read, publish and delete in every repository within half a minute.'
            : `${count(losers, 'account')} will not be able to do what they did in the last 30 days. Builds that use them will fail with 403.`
        }
        confirmLabel={settings?.enforced ? 'Turn permissions off' : 'Turn permissions on'}
        variant={settings?.enforced ? 'danger' : 'primary'}
        onConfirm={() => void turn(!settings?.enforced)}
        onCancel={() => setConfirming(false)}
      />
    </div>
  );
}
