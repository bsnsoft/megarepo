import { useRef, useState } from 'react';
import { api } from '../../api/client';
import Badge from '../../components/Badge';
import Button, { IconButton } from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import DataTable, { type Column } from '../../components/DataTable';
import Dialog from '../../components/Dialog';
import { Field, Select, TextInput } from '../../components/Field';
import Icon from '../../components/Icon';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { RoutingRuleXO } from '../../types/api';

type Open = { dialog: 'create' } | { dialog: 'edit' | 'delete'; rule: RoutingRuleXO };

export default function RoutingRulesPage() {
  const { showToast } = useToast();
  const rules = useLoad(() => api.get<RoutingRuleXO[]>('/routing-rules'), []);
  const [open, setOpen] = useState<Open | null>(null);

  async function handleDelete(rule: RoutingRuleXO) {
    try {
      await api.delete(`/routing-rules/${encodeURIComponent(rule.name)}`);
      showToast('success', `Routing rule "${rule.name}" deleted`);
      setOpen(null);
      await rules.reload();
    } catch (error) {
      showToast('error', errorMessage(error, `Failed to delete "${rule.name}"`));
    }
  }

  const columns: Column<RoutingRuleXO>[] = [
    {
      key: 'name',
      label: 'Name',
      sortable: true,
      wrap: true,
      text: (rule) => `${rule.name} ${rule.description ?? ''}`,
      render: (rule) => (
        <>
          <span className="font-medium text-gray-950">{rule.name}</span>
          {rule.description && <span className="block text-xs text-gray-600">{rule.description}</span>}
        </>
      ),
    },
    {
      key: 'mode',
      label: 'Mode',
      sortable: true,
      render: (rule) => <Badge>{rule.mode === 'BLOCK' ? 'Block' : 'Allow only'}</Badge>,
    },
    {
      key: 'matchers',
      label: 'Paths',
      wrap: true,
      text: (rule) => rule.matchers.join(' '),
      render: (rule) => <span className="break-all font-mono text-xs">{rule.matchers.join(', ')}</span>,
    },
    {
      key: 'repositories',
      label: 'Used by',
      wrap: true,
      text: (rule) => (rule.repositories ?? []).join(' '),
      render: (rule) =>
        rule.repositories?.length ? (
          rule.repositories.join(', ')
        ) : (
          <span className="text-amber-800">No repository, no effect</span>
        ),
    },
    {
      key: '_actions',
      label: '',
      text: () => '',
      render: (rule) => (
        <span className="flex justify-end gap-1.5">
          <Button size="sm" aria-label={`Edit ${rule.name}`} onClick={() => setOpen({ dialog: 'edit', rule })}>
            Edit
          </Button>
          <Button
            size="sm"
            variant="danger"
            aria-label={`Delete ${rule.name}`}
            onClick={() => setOpen({ dialog: 'delete', rule })}
          >
            Delete
          </Button>
        </span>
      ),
    },
  ];

  return (
    <Page
      title="Routing Rules"
      description="Which paths a proxy may ask its upstream for. Assign a rule in the settings of the proxy repository."
      actions={<Button onClick={() => setOpen({ dialog: 'create' })}>Create Rule</Button>}
    >
      <div className="space-y-4">
        <Card padded={false}>
          <Loadable source={rules} what="routing rules">
            {(data) => (
              <DataTable
                columns={columns}
                data={data}
                keyField="name"
                defaultSortKey="name"
                searchable={data.length > 0}
                searchPlaceholder="Filter routing rules"
                emptyMessage="No routing rules configured"
              />
            )}
          </Loadable>
        </Card>
      </div>
      {(open?.dialog === 'create' || open?.dialog === 'edit') && (
        <RuleDialog
          rule={open.dialog === 'edit' ? open.rule : undefined}
          onClose={() => setOpen(null)}
          onSaved={() => {
            setOpen(null);
            void rules.reload();
          }}
        />
      )}
      {/* Confirmation: the patterns would have to be written again. */}
      {open?.dialog === 'delete' && (
        <ConfirmDialog
          open
          title={`Delete routing rule ${open.rule.name}?`}
          message={<p>This cannot be undone.</p>}
          confirmLabel="Delete rule"
          cancelLabel="Keep rule"
          onConfirm={() => handleDelete(open.rule)}
          onCancel={() => setOpen(null)}
        />
      )}
    </Page>
  );
}

function RuleDialog({ rule, onClose, onSaved }: { rule?: RoutingRuleXO; onClose: () => void; onSaved: () => void }) {
  const { showToast } = useToast();
  const [name, setName] = useState(rule?.name ?? '');
  const [description, setDescription] = useState(rule?.description ?? '');
  const [mode, setMode] = useState(rule?.mode ?? 'BLOCK');
  const nextKey = useRef(1);
  const [matchers, setMatchers] = useState(() =>
    (rule?.matchers.length ? rule.matchers : ['']).map((value) => ({ key: nextKey.current++, value })),
  );
  const [errors, setErrors] = useState<{ name?: string; matchers?: string }>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  async function save() {
    const patterns = matchers.map((matcher) => matcher.value.trim()).filter(Boolean);
    const found = {
      ...(name.trim() ? {} : { name: 'Enter a name.' }),
      ...(patterns.length > 0 ? {} : { matchers: 'Enter at least one path pattern.' }),
    };
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;
    const body = { name: name.trim(), description: description.trim(), mode, matchers: patterns };
    setSaving(true);
    try {
      if (rule) await api.put(`/routing-rules/${encodeURIComponent(rule.name)}`, body);
      else await api.post('/routing-rules', body);
      showToast('success', `Routing rule "${body.name}" ${rule ? 'updated' : 'created'}`);
      onSaved();
    } catch (error) {
      setFailure(errorMessage(error, 'The rule could not be saved.'));
      setSaving(false);
    }
  }

  return (
    <Dialog
      title={rule ? `Edit Routing Rule: ${rule.name}` : 'Create Routing Rule'}
      busy={saving}
      onClose={onClose}
      onSubmit={() => void save()}
      footer={
        <>
          <Button onClick={onClose} disabled={saving}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={saving}>
            {rule ? 'Update Rule' : 'Create Rule'}
          </Button>
        </>
      }
    >
      <div className="space-y-4">
        {failure && (
          <Notice tone="danger" title="The rule was not saved">
            {failure}
          </Notice>
        )}
        <Field label="Name" error={errors.name}>
          {(field) => (
            <TextInput {...field} value={name} disabled={!!rule} onChange={(event) => setName(event.target.value)} />
          )}
        </Field>
        <Field label="Description" optional>
          {(field) => (
            <TextInput {...field} value={description} onChange={(event) => setDescription(event.target.value)} />
          )}
        </Field>
        <Field label="Mode">
          {(field) => (
            <Select {...field} value={mode} onChange={(event) => setMode(event.target.value)}>
              <option value="BLOCK">Block: never ask for these paths</option>
              <option value="ALLOW">Allow only: ask for nothing but these paths</option>
            </Select>
          )}
        </Field>
        <div role="group" aria-label="Path patterns">
          <p className="text-sm font-medium text-gray-800">Path patterns</p>
          <p className="mb-2 text-xs text-gray-500">
            Regular expressions for the whole path within the repository, starting with a slash, such as
            /com/example/.*
          </p>
          <div className="space-y-2">
            {matchers.map((matcher, index) => (
              <div key={matcher.key} className="flex items-center gap-1.5">
                <TextInput
                  aria-label={`Pattern ${index + 1}`}
                  aria-invalid={errors.matchers ? true : undefined}
                  className="w-full font-mono"
                  spellCheck={false}
                  value={matcher.value}
                  onChange={(event) =>
                    setMatchers(
                      matchers.map((other) => (other === matcher ? { ...other, value: event.target.value } : other)),
                    )
                  }
                />
                {matchers.length > 1 && (
                  <IconButton
                    label={`Remove pattern ${index + 1}`}
                    onClick={() => setMatchers(matchers.filter((other) => other !== matcher))}
                  >
                    <Icon name="close" size={14} />
                  </IconButton>
                )}
              </div>
            ))}
          </div>
          {errors.matchers && (
            <p role="alert" className="mt-1 text-sm text-red-700">
              {errors.matchers}
            </p>
          )}
          <Button
            size="sm"
            className="mt-2"
            onClick={() => setMatchers([...matchers, { key: nextKey.current++, value: '' }])}
          >
            <Icon name="plus" size={13} />
            Add pattern
          </Button>
        </div>
      </div>
    </Dialog>
  );
}
