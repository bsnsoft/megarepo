import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../../api/client';
import Button from '../../../components/Button';
import ConfirmDialog from '../../../components/ConfirmDialog';
import DataTable, { type Column } from '../../../components/DataTable';
import Loadable from '../../../components/Loadable';
import Notice from '../../../components/Notice';
import Page, { Card } from '../../../components/Page';
import { useToast } from '../../../components/Toast';
import { errorMessage, formatCount, formatDateTime } from '../../../lib/format';
import { useLoad } from '../../../lib/useLoad';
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

interface LossRow extends RepositoryPermissionLoss {
  key: string;
}

const LOSS_COLUMNS: Column<LossRow>[] = [
  {
    key: 'userId',
    label: 'Account',
    sortable: true,
    render: (loss) => (
      <span className="font-medium text-gray-950">{loss.guest ? 'Anonymous access' : loss.userId}</span>
    ),
  },
  { key: 'repository', label: 'Repository', sortable: true },
  {
    key: 'permission',
    label: 'What it did',
    text: (loss) => ACTIVITY[loss.permission],
    render: (loss) => ACTIVITY[loss.permission],
  },
  {
    key: 'requests',
    label: 'Requests',
    sortable: true,
    sortType: 'number',
    align: 'right',
    render: (loss) => loss.requests.toLocaleString(),
  },
  {
    key: 'lastAt',
    label: 'Last time',
    sortable: true,
    sortType: 'date',
    text: () => '',
    render: (loss) => formatDateTime(loss.lastAt),
  },
  {
    key: 'missing',
    label: 'Missing permission',
    text: (loss) => loss.permission,
    render: (loss) => (
      <>
        {loss.permission}
        {!loss.certain && (loss.permission === 'edit' ? ' (only to replace)' : ' (for some clients)')}
      </>
    ),
  },
];

/** The switch for permissions per repository, next to what turning it on would change. */
export default function RepositoryPermissionsPage() {
  const settings = useLoad(() => api.get<RepositoryPermissionSettings>('/security/repository-permissions'), []);
  return (
    <Page title="Repository Permissions" description="Whether roles decide who may use which repository.">
      <Loadable source={settings} what="repository permissions">
        {(data) =>
          data.enforced ? (
            <Enforced settings={data} onChanged={settings.reload} />
          ) : (
            <NotEnforced settings={data} onChanged={settings.reload} />
          )
        }
      </Loadable>
    </Page>
  );
}

interface StateProps {
  settings: RepositoryPermissionSettings;
  onChanged: () => Promise<void>;
}

/** Turns the permissions on or off and says how that went. */
function useSwitch(onChanged: () => Promise<void>) {
  const { showToast } = useToast();
  const [saving, setSaving] = useState(false);
  const [confirming, setConfirming] = useState(false);

  async function turn(enforced: boolean) {
    setSaving(true);
    try {
      await api.put('/security/repository-permissions', { enforced });
      setConfirming(false);
      showToast('success', enforced ? 'Repository permissions are enforced' : 'Repository permissions are turned off');
      await onChanged();
    } catch (error) {
      showToast('error', errorMessage(error, 'The setting could not be saved'));
    } finally {
      setSaving(false);
    }
  }

  return { saving, turn, confirming, setConfirming };
}

function LastChange({ settings }: { settings: RepositoryPermissionSettings }) {
  return (
    settings.updatedBy && (
      <p className="mt-2 text-xs text-gray-600">
        Changed by {settings.updatedBy}, {formatDateTime(settings.updatedAt)}
      </p>
    )
  );
}

function Enforced({ settings, onChanged }: StateProps) {
  const { turn, confirming, setConfirming } = useSwitch(onChanged);
  return (
    <>
      <Card
        title="Enforced"
        actions={
          <Button variant="danger" onClick={() => setConfirming(true)}>
            Turn permissions off
          </Button>
        }
      >
        <p className="text-sm text-gray-800">
          An account can use a repository only if one of its{' '}
          <Link to="/admin/roles" className="text-blue-700 underline">
            roles
          </Link>{' '}
          allows it.
        </p>
        <LastChange settings={settings} />
      </Card>
      {/* Confirmation: every account can delete everything at once, and nobody notices before it happens. */}
      <ConfirmDialog
        open={confirming}
        title="Turn repository permissions off?"
        message={
          <p>Every account will be able to read, publish and delete in every repository within half a minute.</p>
        }
        confirmLabel="Turn permissions off"
        cancelLabel="Keep permissions on"
        onConfirm={() => turn(false)}
        onCancel={() => setConfirming(false)}
      />
    </>
  );
}

function NotEnforced({ settings, onChanged }: StateProps) {
  const preview = useLoad(
    () => api.get<RepositoryPermissionPreview>('/security/repository-permissions/preview'),
    [],
  );
  const { saving, turn, confirming, setConfirming } = useSwitch(onChanged);
  const losses = preview.data?.losses ?? [];
  const losers = new Set(losses.filter((loss) => loss.certain).map((loss) => loss.userId)).size;
  return (
    <div className="space-y-4">
      <Card
        title="Not enforced"
        actions={
          // Not before it is known who would lose access.
          preview.data && (
            <Button variant="primary" busy={saving} onClick={() => (losers > 0 ? setConfirming(true) : void turn(true))}>
              Turn permissions on
            </Button>
          )
        }
      >
        <p className="text-sm text-gray-800">
          Every account can read, publish and delete in every repository, whatever its roles say.
        </p>
        <LastChange settings={settings} />
      </Card>
      {preview.data?.coveredSince && (
        <Notice tone="warning">
          The audit log only goes back to {formatDateTime(preview.data.coveredSince)}. Accounts that have not been active
          since then are missing here.
        </Notice>
      )}
      <Card
        title="Who would lose access"
        description="What accounts did in the last 30 days that their roles do not allow."
        padded={false}
      >
        <Loadable source={preview} what="the audit log">
          {() => (
            <DataTable
              columns={LOSS_COLUMNS}
              data={losses.map((loss) => ({
                ...loss,
                key: `${loss.guest}/${loss.userId}/${loss.repository}/${loss.permission}`,
              }))}
              keyField="key"
              searchable={losses.length > 0}
              searchPlaceholder="Filter by account or repository"
              emptyMessage="Nobody. Everything that was downloaded, published or deleted is allowed by a role."
            />
          )}
        </Loadable>
      </Card>
      <p className="max-w-3xl text-sm text-gray-700">
        Give accounts in the list a role that allows it under{' '}
        <Link to="/admin/users" className="text-blue-700 underline">
          Users
        </Link>
        , or change the role under{' '}
        <Link to="/admin/roles" className="text-blue-700 underline">
          Roles
        </Link>
        . The audit log does not contain who creates or changes repositories: accounts that do need the role{' '}
        <code className="font-mono">nx-repository-manager</code>.
      </p>
      {/* Confirmation: builds of the accounts in the table stop at once. */}
      <ConfirmDialog
        open={confirming}
        title="Turn repository permissions on?"
        message={
          <p>
            {formatCount(losers, 'account')} will not be able to do what they did in the last 30 days. Builds that use
            them will fail with 403.
          </p>
        }
        confirmLabel="Turn permissions on"
        variant="primary"
        onConfirm={() => turn(true)}
        onCancel={() => setConfirming(false)}
      />
    </div>
  );
}
