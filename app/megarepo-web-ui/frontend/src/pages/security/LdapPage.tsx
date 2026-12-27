import { useState } from 'react';
import { api } from '../../api/client';
import Badge from '../../components/Badge';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import DataTable, { type Column } from '../../components/DataTable';
import EmptyState from '../../components/EmptyState';
import Loadable from '../../components/Loadable';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { LdapServerXO } from '../../types/api';
import LdapServerDialog from './LdapServerDialog';

type Open = { dialog: 'create' } | { dialog: 'edit' | 'delete'; server: LdapServerXO };

export default function LdapPage() {
  const { showToast } = useToast();
  const servers = useLoad(() => api.get<LdapServerXO[]>('/security/ldap'), []);
  const [open, setOpen] = useState<Open | null>(null);
  const [verifying, setVerifying] = useState<string | null>(null);

  async function verify({ name }: LdapServerXO) {
    setVerifying(name);
    try {
      const { success } = await api.post<{ success: boolean }>(`/security/ldap/${encodeURIComponent(name)}/verify`);
      if (success) showToast('success', `LDAP server "${name}" answers and accepts the login`);
      else showToast('error', `LDAP server "${name}" does not answer or refuses the login. The log of the server says why.`);
    } catch (error) {
      showToast('error', errorMessage(error, `Failed to verify "${name}"`));
    } finally {
      setVerifying(null);
    }
  }

  async function handleDelete({ name }: LdapServerXO) {
    try {
      await api.delete(`/security/ldap/${encodeURIComponent(name)}`);
      showToast('success', `LDAP server "${name}" deleted`);
      setOpen(null);
      await servers.reload();
    } catch (error) {
      showToast('error', errorMessage(error, `Failed to delete "${name}"`));
    }
  }

  const columns: Column<LdapServerXO>[] = [
    { key: 'name', label: 'Name', render: (server) => <span className="font-medium text-gray-950">{server.name}</span> },
    {
      key: 'hostname',
      label: 'Address',
      render: (server) => (
        <code className="font-mono text-xs">
          {server.protocol}://{server.hostname}:{server.port}
        </code>
      ),
    },
    { key: 'searchBase', label: 'Search Base', wrap: true },
    {
      key: 'enabled',
      label: 'State',
      render: (server) => (
        <Badge variant={server.enabled ? 'success' : 'default'}>{server.enabled ? 'Enabled' : 'Disabled'}</Badge>
      ),
    },
    {
      key: '_actions',
      label: '',
      render: (server) => (
        <span className="flex justify-end gap-1.5">
          <Button
            size="sm"
            aria-label={`Verify ${server.name}`}
            busy={verifying === server.name}
            onClick={() => void verify(server)}
          >
            Verify
          </Button>
          <Button size="sm" aria-label={`Edit ${server.name}`} onClick={() => setOpen({ dialog: 'edit', server })}>
            Edit
          </Button>
          <Button
            size="sm"
            variant="danger"
            aria-label={`Delete ${server.name}`}
            onClick={() => setOpen({ dialog: 'delete', server })}
          >
            Delete
          </Button>
        </span>
      ),
    },
  ];

  const addButton = (
    <Button variant="primary" onClick={() => setOpen({ dialog: 'create' })}>
      Add Server
    </Button>
  );

  return (
    <Page
      title="LDAP Configuration"
      description="Directories whose accounts can sign in. They are asked in this order."
      actions={!!servers.data?.length && addButton}
    >
      <Card padded={false}>
        <Loadable source={servers} what="the LDAP configuration">
          {(data) => (
            <DataTable
              columns={columns}
              data={data}
              keyField="name"
              searchable={false}
              emptyMessage={
                <EmptyState
                  title="No LDAP Servers Configured"
                  description="Without one, people sign in with the accounts under Users. With one, they can use the account of your directory."
                  action={addButton}
                />
              }
            />
          )}
        </Loadable>
      </Card>
      {(open?.dialog === 'create' || open?.dialog === 'edit') && (
        <LdapServerDialog
          server={open.dialog === 'edit' ? open.server : undefined}
          sortOrder={servers.data?.length ?? 0}
          onClose={() => setOpen(null)}
          onSaved={() => {
            setOpen(null);
            void servers.reload();
          }}
        />
      )}
      {/* Confirmation: it locks people out, and the bind password cannot be read back. */}
      {open?.dialog === 'delete' && (
        <ConfirmDialog
          open
          title={`Delete LDAP server ${open.server.name}?`}
          message={<p>People who sign in with an account of this directory can no longer do so.</p>}
          confirmLabel="Delete server"
          cancelLabel="Keep server"
          onConfirm={() => handleDelete(open.server)}
          onCancel={() => setOpen(null)}
        />
      )}
    </Page>
  );
}
