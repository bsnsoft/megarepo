import { useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../api/client';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import DataTable, { type Column } from '../../components/DataTable';
import EmptyState from '../../components/EmptyState';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage, formatCount } from '../../lib/format';
import { formatLabel } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import type { CleanupPolicyXO, Repository } from '../../types/api';
import { appliesNowhere, describeCriteria } from './cleanupPolicy';
import PolicyDialog from './PolicyDialog';
import PreviewDialog from './PreviewDialog';

type Open = { dialog: 'create' } | { dialog: 'edit' | 'preview' | 'delete'; policy: CleanupPolicyXO };

export default function CleanupPoliciesPage() {
  const { showToast } = useToast();
  const policies = useLoad(() => api.get<CleanupPolicyXO[]>('/cleanup-policies'), []);
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const [open, setOpen] = useState<Open | null>(null);
  const idle = (policies.data ?? []).filter(appliesNowhere);

  async function handleDelete(policy: CleanupPolicyXO) {
    try {
      await api.delete(`/cleanup-policies/${encodeURIComponent(policy.name)}`);
      showToast('success', `Policy "${policy.name}" deleted`);
      setOpen(null);
      await policies.reload();
    } catch (error) {
      showToast('error', errorMessage(error, `Failed to delete "${policy.name}"`));
    }
  }

  const columns: Column<CleanupPolicyXO>[] = [
    {
      key: 'name',
      label: 'Name',
      sortable: true,
      text: (policy) => `${policy.name} ${policy.notes ?? ''}`,
      render: (policy) => (
        <>
          <span className="font-medium text-gray-950">{policy.name}</span>
          {policy.notes && <span className="block text-xs text-gray-600">{policy.notes}</span>}
        </>
      ),
      wrap: true,
    },
    {
      key: 'criteria',
      label: 'Deletes',
      wrap: true,
      text: (policy) => describeCriteria(policy.criteria) ?? '',
      render: (policy) =>
        policy.unknownCriteria?.length ? (
          <span className="font-medium text-amber-900">
            Nothing, because of unknown criteria: {policy.unknownCriteria.join(', ')}
          </span>
        ) : (
          (describeCriteria(policy.criteria) ?? 'Nothing, it has no criteria')
        ),
    },
    {
      key: 'format',
      label: 'Format',
      sortable: true,
      render: (policy) => (policy.format ? formatLabel(policy.format) : 'All'),
    },
    {
      key: 'repositories',
      label: 'Applies to',
      wrap: true,
      text: (policy) => (policy.repositories ?? []).join(' '),
      render: (policy) =>
        appliesNowhere(policy) ? (
          <span className="font-medium text-amber-900">No repository</span>
        ) : (
          policy.repositories?.join(', ')
        ),
    },
    {
      key: '_actions',
      label: '',
      text: () => '',
      render: (policy) => (
        <span className="flex justify-end gap-1.5">
          <Button size="sm" aria-label={`Preview ${policy.name}`} onClick={() => setOpen({ dialog: 'preview', policy })}>
            Preview
          </Button>
          <Button size="sm" aria-label={`Edit ${policy.name}`} onClick={() => setOpen({ dialog: 'edit', policy })}>
            Edit
          </Button>
          <Button
            size="sm"
            variant="danger"
            aria-label={`Delete ${policy.name}`}
            onClick={() => setOpen({ dialog: 'delete', policy })}
          >
            Delete
          </Button>
        </span>
      ),
    },
  ];

  const createButton = (
    <Button variant="primary" onClick={() => setOpen({ dialog: 'create' })}>
      Create Policy
    </Button>
  );

  return (
    <Page
      title="Cleanup Policies"
      description={
        <>
          Rules for what may be deleted. The task{' '}
          <Link className="text-blue-700 hover:underline" to="/admin/tasks">
            Repository cleanup
          </Link>{' '}
          applies them.
        </>
      }
      actions={policies.data && policies.data.length > 0 && createButton}
    >
      <div className="space-y-4">
        {idle.length > 0 && (
          <Notice tone="warning" title={`${formatCount(idle.length, 'policy', 'policies')} without a repository`}>
            {idle.map((policy) => policy.name).join(', ')} will delete nothing until you choose where to apply{' '}
            {idle.length === 1 ? 'it' : 'them'}.
          </Notice>
        )}
        <Card padded={false}>
          <Loadable source={policies} what="cleanup policies">
            {(data) => (
              <DataTable
                columns={columns}
                data={data}
                keyField="name"
                defaultSortKey="name"
                searchable={data.length > 0}
                searchPlaceholder="Filter policies"
                emptyMessage={
                  <EmptyState
                    title="No Cleanup Policies"
                    description="Without one, everything is kept. A policy deletes old or unused files automatically, so that the disk does not fill up."
                    action={createButton}
                  />
                }
              />
            )}
          </Loadable>
        </Card>
      </div>

      {(open?.dialog === 'create' || open?.dialog === 'edit') && (
        <PolicyDialog
          policy={open.dialog === 'edit' ? open.policy : undefined}
          repositories={repositories.data ?? []}
          onClose={() => setOpen(null)}
          onSaved={() => {
            setOpen(null);
            void policies.reload();
          }}
        />
      )}
      {open?.dialog === 'preview' && (
        <PreviewDialog policy={open.policy} repositories={repositories.data ?? []} onClose={() => setOpen(null)} />
      )}
      {/* Confirmation: the policy would have to be written again. No artifact is touched. */}
      {open?.dialog === 'delete' && (
        <ConfirmDialog
          open
          title={`Delete policy ${open.policy.name}?`}
          message={
            <p>
              No artifacts are deleted, only the rule.
              {!appliesNowhere(open.policy) &&
                ` From then on nothing is cleaned up by it in ${open.policy.repositories?.join(', ')}.`}
            </p>
          }
          confirmLabel="Delete policy"
          cancelLabel="Keep policy"
          onConfirm={() => handleDelete(open.policy)}
          onCancel={() => setOpen(null)}
        />
      )}
    </Page>
  );
}
