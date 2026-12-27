import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import DataTable, { type Column } from '../../components/DataTable';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { disksOf, levelOf, type Disk } from '../../lib/disks';
import { errorMessage, formatBytes, formatCount } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { BlobStore, BlobStoreCheck } from '../../types/api';
import CheckCard from './CheckCard';
import CreateBlobStoreDialog from './CreateBlobStoreDialog';

export default function BlobStoresPage() {
  const { showToast } = useToast();
  const stores = useLoad(() => api.get<BlobStore[]>('/blobstores'), []);
  const checks = useLoad(() => api.get<BlobStoreCheck[]>('/admin/blob-store-checks'), []);
  const [creating, setCreating] = useState(false);
  const [deleting, setDeleting] = useState<BlobStore | null>(null);

  async function handleDelete(store: BlobStore) {
    try {
      await api.delete(`/blobstores/${encodeURIComponent(store.name)}`);
      showToast('success', `Blob store "${store.name}" deleted`);
      setDeleting(null);
      await stores.reload();
    } catch (error) {
      showToast('error', errorMessage(error, `Failed to delete "${store.name}"`));
    }
  }

  const checkList = Array.isArray(checks.data) ? checks.data : [];
  const waitingIn = (store: BlobStore) => checkList.find((check) => check.blobStore === store.name)?.waiting;

  const columns: Column<BlobStore>[] = [
    { key: 'name', label: 'Name', sortable: true, render: (store) => <span className="font-medium text-gray-950">{store.name}</span> },
    {
      key: 'type',
      label: 'Type',
      sortable: true,
      render: (store) => (store.type.toLowerCase() === 's3' ? 'S3' : 'File'),
    },
    {
      key: 'blobCount',
      label: 'Files',
      sortable: true,
      sortType: 'number',
      align: 'right',
      render: (store) => store.blobCount.toLocaleString(),
    },
    {
      key: 'totalSizeInBytes',
      label: 'Size',
      sortable: true,
      sortType: 'number',
      align: 'right',
      render: (store) => formatBytes(store.totalSizeInBytes),
    },
    {
      key: 'waiting',
      label: 'To be deleted',
      align: 'right',
      text: () => '',
      render: (store) => {
        const waiting = waitingIn(store);
        return waiting && waiting.blobs > 0 ? (
          <span title={formatCount(waiting.blobs, 'file')}>{formatBytes(waiting.bytes)}</span>
        ) : (
          '–'
        );
      },
    },
    {
      key: 'repositories',
      label: 'Used by',
      wrap: true,
      text: (store) => (store.repositories ?? []).join(' '),
      render: (store) =>
        store.repositories?.length ? (
          store.repositories.map((name, index) => (
            <span key={name}>
              {index > 0 && ', '}
              <Link className="text-blue-700 hover:underline" to={`/admin/repositories/${name}`}>
                {name}
              </Link>
            </span>
          ))
        ) : (
          <span className="text-gray-600">No repository</span>
        ),
    },
    {
      key: '_actions',
      label: '',
      text: () => '',
      render: (store) => (
        <span className="flex justify-end">
          <Button
            size="sm"
            variant="danger"
            aria-label={`Delete blob store ${store.name}`}
            disabled={!!store.repositories?.length}
            title={store.repositories?.length ? 'Repositories keep their files here.' : undefined}
            onClick={() => setDeleting(store)}
          >
            Delete
          </Button>
        </span>
      ),
    },
  ];

  return (
    <Page
      title="Blob Stores"
      description="Where the files of the repositories are kept."
      actions={
        <Button variant="primary" onClick={() => setCreating(true)}>
          Create Blob Store
        </Button>
      }
    >
      <Loadable source={stores} what="blob stores">
        {(data) => (
          <div className="space-y-4">
            <Disks disks={disksOf(data)} waiting={checkList.map((check) => check.waiting)} />
            <Card padded={false}>
              <DataTable
                columns={columns}
                data={data}
                keyField="name"
                defaultSortKey="name"
                searchPlaceholder="Filter blob stores"
                emptyMessage="No blob stores configured"
              />
            </Card>
            <Loadable source={checks} what="the result of the last check">
              {() => <CheckCard checks={checkList} />}
            </Loadable>
          </div>
        )}
      </Loadable>
      {creating && (
        <CreateBlobStoreDialog
          onClose={() => setCreating(false)}
          onCreated={() => {
            setCreating(false);
            void stores.reload();
          }}
        />
      )}
      {/* Confirmation: the settings are gone, and with S3 the keys, which cannot be read back. */}
      {deleting && (
        <ConfirmDialog
          open
          title={`Delete blob store ${deleting.name}?`}
          message={<p>No repository uses it. MegaRepo forgets its settings. Files that are still in it stay where they are.</p>}
          confirmLabel="Delete blob store"
          cancelLabel="Keep blob store"
          onConfirm={() => handleDelete(deleting)}
          onCancel={() => setDeleting(null)}
        />
      )}
    </Page>
  );
}

const BAR = { ok: 'bg-blue-600', warning: 'bg-amber-600', critical: 'bg-red-600' };

/** Fullness belongs to the disk. A bar for each of a dozen stores on it would say the same a dozen times. */
function Disks({ disks, waiting }: { disks: Disk[]; waiting: BlobStoreCheck['waiting'][] }) {
  if (disks.length === 0) return null;
  const files = waiting.reduce((sum, item) => sum + item.blobs, 0);
  const bytes = waiting.reduce((sum, item) => sum + item.bytes, 0);
  return (
    <Card title={disks.length === 1 ? 'Disk' : 'Disks'}>
      <ul className="space-y-4">
        {disks.map((disk) => {
          const level = levelOf(disk);
          return (
            <li key={disk.stores[0]}>
              <div className="mb-1 flex flex-wrap justify-between gap-x-4 text-sm">
                <span className="font-medium text-gray-950">
                  {disk.usedPercent} % full, {formatBytes(disk.available)} free of {formatBytes(disk.capacity)}
                  <span className="font-normal text-gray-600"> (with everything else on this disk)</span>
                </span>
                {disks.length > 1 && <span className="text-gray-600">{disk.stores.join(', ')}</span>}
              </div>
              <div
                role="meter"
                aria-label="Used space"
                aria-valuemin={0}
                aria-valuemax={100}
                aria-valuenow={disk.usedPercent}
                className="h-2 max-w-2xl overflow-hidden rounded-full bg-gray-200"
              >
                <div className={`h-full ${BAR[level]}`} style={{ width: `${disk.usedPercent}%` }} />
              </div>
              {level !== 'ok' && (
                <Notice tone={level === 'critical' ? 'danger' : 'warning'} className="mt-2 max-w-2xl">
                  Without free space, uploads and proxies fail. A{' '}
                  <Link className="font-medium underline" to="/admin/cleanup">
                    cleanup policy
                  </Link>{' '}
                  deletes what is old. The space is free a day later, see below.
                </Notice>
              )}
            </li>
          );
        })}
      </ul>
      {files > 0 && (
        <p className="mt-4 text-sm text-gray-800">
          <strong className="font-semibold">{formatBytes(bytes)}</strong> in {formatCount(files, 'file')} of deleted and
          replaced artifacts will be free soon. The task{' '}
          <Link className="font-medium text-blue-700 underline" to="/admin/tasks">
            Compact blob store
          </Link>{' '}
          deletes them when the grace period is over, 24 hours if nothing else is configured.
        </p>
      )}
    </Card>
  );
}
