import { useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import Dialog from '../../components/Dialog';
import { Checkbox, Field, Select, TextInput } from '../../components/Field';
import Notice from '../../components/Notice';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import type { LdapServerXO } from '../../types/api';

const DEFAULT_SERVER: Omit<LdapServerXO, 'sortOrder'> = {
  name: '',
  protocol: 'ldap',
  hostname: '',
  port: 389,
  searchBase: '',
  authScheme: 'simple',
  authUsername: null,
  authPassword: null,
  connectionTimeout: 30,
  retryDelay: 0,
  maxRetries: 3,
  userBaseDn: 'ou=users',
  userSubtree: true,
  userObjectClass: 'inetOrgPerson',
  userIdAttribute: 'uid',
  userNameAttribute: 'cn',
  userEmailAttribute: 'mail',
  ldapGroupsAsRoles: false,
  groupType: 'static',
  groupBaseDn: 'ou=groups',
  groupSubtree: true,
  groupObjectClass: 'groupOfUniqueNames',
  groupIdAttribute: 'cn',
  groupMemberAttribute: 'uniqueMember',
  groupMemberFormat: null,
  userMemberOfAttribute: null,
  enabled: true,
};

type Key = keyof typeof DEFAULT_SERVER;

interface FormField {
  key: Key;
  label: string;
  type?: 'text' | 'number' | 'password' | 'select' | 'checkbox';
  options?: { value: string; label: string }[];
  placeholder?: string;
  hint?: string;
  required?: boolean;
}

const SECTIONS: { title: string; fields: FormField[] }[] = [
  {
    title: 'Connection',
    fields: [
      { key: 'name', label: 'Name', required: true, placeholder: 'e.g. corporate-ldap' },
      {
        key: 'protocol',
        label: 'Protocol',
        type: 'select',
        options: [
          { value: 'ldap', label: 'ldap, not encrypted' },
          { value: 'ldaps', label: 'ldaps, encrypted' },
        ],
      },
      { key: 'hostname', label: 'Hostname', required: true, placeholder: 'ldap.example.com' },
      { key: 'port', label: 'Port', type: 'number', hint: 'Usually 389 for ldap and 636 for ldaps.' },
      { key: 'searchBase', label: 'Search Base', required: true, placeholder: 'dc=example,dc=com' },
      {
        key: 'authScheme',
        label: 'Login',
        type: 'select',
        options: [
          { value: 'simple', label: 'Simple Authentication' },
          { value: 'none', label: 'Anonymous' },
          { value: 'DIGEST-MD5', label: 'DIGEST-MD5' },
          { value: 'CRAM-MD5', label: 'CRAM-MD5' },
        ],
      },
      { key: 'authUsername', label: 'Login Name', placeholder: 'cn=admin,dc=example,dc=com' },
      { key: 'authPassword', label: 'Login Password', type: 'password' },
      { key: 'connectionTimeout', label: 'Connection Timeout (s)', type: 'number' },
      { key: 'retryDelay', label: 'Retry Delay (s)', type: 'number' },
      { key: 'maxRetries', label: 'Max Retries', type: 'number' },
      { key: 'enabled', label: 'Enabled', type: 'checkbox' },
    ],
  },
  {
    title: 'User Mapping',
    fields: [
      { key: 'userBaseDn', label: 'User Base DN', placeholder: 'ou=users' },
      { key: 'userObjectClass', label: 'User Object Class', placeholder: 'inetOrgPerson' },
      { key: 'userIdAttribute', label: 'User ID Attribute', placeholder: 'uid' },
      { key: 'userNameAttribute', label: 'User Name Attribute', placeholder: 'cn' },
      { key: 'userEmailAttribute', label: 'User Email Attribute', placeholder: 'mail' },
      { key: 'userSubtree', label: 'Search below the base DN as well', type: 'checkbox' },
    ],
  },
  {
    title: 'Group Mapping',
    fields: [
      { key: 'ldapGroupsAsRoles', label: 'Map LDAP Groups as Roles', type: 'checkbox' },
      {
        key: 'groupType',
        label: 'Group Type',
        type: 'select',
        options: [
          { value: 'static', label: 'Static Groups' },
          { value: 'dynamic', label: 'Dynamic Groups' },
        ],
      },
      { key: 'groupBaseDn', label: 'Group Base DN', placeholder: 'ou=groups' },
      { key: 'groupObjectClass', label: 'Group Object Class', placeholder: 'groupOfUniqueNames' },
      { key: 'groupIdAttribute', label: 'Group ID Attribute', placeholder: 'cn' },
      { key: 'groupMemberAttribute', label: 'Group Member Attribute', placeholder: 'uniqueMember' },
      {
        key: 'groupMemberFormat',
        label: 'Group Member Format',
        placeholder: 'uid=${username},ou=users,dc=example,dc=com',
      },
      { key: 'userMemberOfAttribute', label: 'User Member-Of Attribute', placeholder: 'memberOf' },
      { key: 'groupSubtree', label: 'Search below the base DN as well', type: 'checkbox' },
    ],
  },
];

export default function LdapServerDialog({
  server,
  sortOrder,
  onClose,
  onSaved,
}: {
  /** Left out to add one. */
  server?: LdapServerXO;
  /** Where a new one goes: behind those that are there. */
  sortOrder: number;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { showToast } = useToast();
  const [form, setForm] = useState<Record<Key, unknown>>(() => ({ ...DEFAULT_SERVER, ...server }));
  const [errors, setErrors] = useState<Partial<Record<Key, string>>>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  function change(key: Key, value: unknown) {
    setForm((current) => ({
      ...current,
      [key]: value,
      // The usual port goes with the protocol, unless another one was entered.
      ...(key === 'protocol' && [389, 636].includes(Number(current.port))
        ? { port: value === 'ldaps' ? 636 : 389 }
        : {}),
    }));
    setErrors((current) => ({ ...current, [key]: undefined }));
  }

  async function save() {
    const found: Partial<Record<Key, string>> = {};
    for (const field of SECTIONS.flatMap((section) => section.fields)) {
      const value = String(form[field.key] ?? '').trim();
      if (field.required && !value) found[field.key] = `Enter the ${field.label.toLowerCase()}.`;
      if (field.type === 'number' && !/^\d{1,6}$/.test(value)) found[field.key] = 'Enter a whole number.';
    }
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;

    const numbers = Object.fromEntries(
      SECTIONS.flatMap((section) => section.fields)
        .filter((field) => field.type === 'number')
        .map((field) => [field.key, Number(form[field.key])]),
    );
    const body = { ...form, ...numbers, sortOrder: server?.sortOrder ?? sortOrder };
    setSaving(true);
    try {
      if (server) await api.put(`/security/ldap/${encodeURIComponent(server.name)}`, body);
      else await api.post('/security/ldap', body);
      showToast('success', `LDAP server "${form.name}" ${server ? 'saved' : 'added'}`);
      onSaved();
    } catch (error) {
      setFailure(errorMessage(error, 'The server could not be saved.'));
      setSaving(false);
    }
  }

  return (
    <Dialog
      title={server ? `Edit LDAP Server: ${server.name}` : 'Add LDAP Server'}
      width="lg"
      busy={saving}
      onClose={onClose}
      onSubmit={() => void save()}
      footer={
        <>
          <Button onClick={onClose} disabled={saving}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={saving}>
            {server ? 'Save Server' : 'Add Server'}
          </Button>
        </>
      }
    >
      <div className="space-y-6">
        {failure && (
          <Notice tone="danger" title="The server was not saved">
            {failure}
          </Notice>
        )}
        {SECTIONS.map((section) => (
          <fieldset key={section.title}>
            <legend className="mb-3 text-sm font-semibold text-gray-900">{section.title}</legend>
            <div className="grid gap-4 sm:grid-cols-2">
              {section.fields.map((field) => {
                const value = form[field.key];
                if (field.type === 'checkbox') {
                  return (
                    <div key={field.key} className="sm:col-span-2">
                      <Checkbox
                        label={field.label}
                        checked={!!value}
                        onChange={(event) => change(field.key, event.target.checked)}
                      />
                    </div>
                  );
                }
                return (
                  <Field
                    key={field.key}
                    label={field.label}
                    error={errors[field.key]}
                    hint={
                      field.key === 'authPassword' && server
                        ? 'Leave it blank to keep the stored password.'
                        : field.hint
                    }
                  >
                    {(control) =>
                      field.type === 'select' ? (
                        <Select
                          {...control}
                          value={String(value ?? '')}
                          onChange={(event) => change(field.key, event.target.value)}
                        >
                          {field.options?.map((option) => (
                            <option key={option.value} value={option.value}>
                              {option.label}
                            </option>
                          ))}
                        </Select>
                      ) : (
                        <TextInput
                          {...control}
                          type={field.type === 'password' ? 'password' : 'text'}
                          inputMode={field.type === 'number' ? 'numeric' : undefined}
                          autoComplete={field.type === 'password' ? 'new-password' : 'off'}
                          value={value == null ? '' : String(value)}
                          placeholder={field.placeholder}
                          disabled={field.key === 'name' && !!server}
                          onChange={(event) => change(field.key, event.target.value)}
                        />
                      )
                    }
                  </Field>
                );
              })}
            </div>
          </fieldset>
        ))}
      </div>
    </Dialog>
  );
}
