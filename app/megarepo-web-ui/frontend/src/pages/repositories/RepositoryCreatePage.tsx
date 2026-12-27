import { useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { api, ApiError } from '../../api/client';
import { useAuth } from '../../auth/AuthContext';
import Button, { LinkButton } from '../../components/Button';
import { Checkbox, Field, Select, TextInput } from '../../components/Field';
import FormatBadge from '../../components/FormatBadge';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import TypeBadge from '../../components/TypeBadge';
import { errorMessage } from '../../lib/format';
import { FORMATS, formatLabel, kindOf, type RepositoryKind } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import type { BlobStore, CreateRepositoryRequest, Repository } from '../../types/api';
import {
  attributesOf,
  kindLabel,
  newSettings,
  validateName,
  validateSettings,
  type RepositorySettings,
  type SettingsErrors,
} from './repositorySettings';
import SettingsFields from './SettingsFields';

const KINDS: { value: RepositoryKind; description: string }[] = [
  { value: 'hosted', description: 'Stores what you publish' },
  { value: 'proxy', description: 'Fetches from an upstream and keeps a copy' },
  { value: 'group', description: 'Makes several repositories available at one address' },
];

/** The recipe is part of the address, so the back button of the browser leads from the form to the choice. */
export default function RepositoryCreatePage() {
  const [params] = useSearchParams();
  const format = FORMATS.find((candidate) => candidate.value === params.get('format'))?.value;
  const kind = KINDS.find((candidate) => candidate.value === params.get('type'))?.value;
  return format && kind ? <CreateForm key={`${format}-${kind}`} format={format} kind={kind} /> : <Recipes />;
}

function Recipes() {
  const [, setParams] = useSearchParams();
  return (
    <Page
      title="Create Repository"
      description="Choose what it is for. Format and type cannot be changed later."
      back={{ to: '/admin/repositories', label: 'Repositories' }}
    >
      <Card padded={false} className="max-w-5xl">
        <div className="relative overflow-x-auto">
          <table className="w-full">
            <thead>
              <tr>
                <td className="border-b border-gray-200 bg-gray-50" />
                {KINDS.map((kind) => (
                  <th
                    key={kind.value}
                    scope="col"
                    className="border-b border-gray-200 bg-gray-50 px-3 py-2.5 text-left align-top font-normal normal-case tracking-normal whitespace-normal"
                  >
                    <span className="block text-sm font-semibold text-gray-900">{kindLabel(kind.value)}</span>
                    <span className="block text-xs text-gray-500">{kind.description}</span>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {FORMATS.map((format) => (
                <tr key={format.value} className="border-b border-gray-100 last:border-b-0">
                  <th scope="row" className="px-4 py-2.5 text-left font-normal">
                    <span className="block text-sm font-semibold text-gray-900">{format.label}</span>
                    <span className="block text-xs text-gray-500">{format.description}</span>
                  </th>
                  {KINDS.map((kind) => (
                    <td key={kind.value} className="px-3 py-2.5">
                      <Button
                        aria-label={`${format.label} (${kindLabel(kind.value)})`}
                        onClick={() => setParams({ format: format.value, type: kind.value })}
                      >
                        {format.label} {kind.value}
                      </Button>
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </Card>
    </Page>
  );
}

function CreateForm({ format, kind }: { format: string; kind: RepositoryKind }) {
  const navigate = useNavigate();
  const { showToast } = useToast();
  /**
   * Creating a repository is open to any logged-in account on purpose — the
   * documented provisioning recipes do it with one — but `GET
   * /api/v1/blobstores` behind the picker below is administrator-only, because
   * a blob store's config carries its S3 credentials in clear text.
   *
   * So the page stays, and only the picker changes shape: an administrator
   * chooses from the real list, everyone else types the store's name with the
   * reason spelled out. Anything else would have been worse in one of two
   * ways — firing a request that can only 403, or leaving a select whose
   * single silent option pretends the instance has one blob store.
   */
  const { isAdmin } = useAuth();
  const [name, setName] = useState('');
  const [blobStoreName, setBlobStoreName] = useState('default');
  const [settings, setSettings] = useState<RepositorySettings>(() => newSettings(format));
  const [groups, setGroups] = useState<string[]>([]);
  const [errors, setErrors] = useState<SettingsErrors & { name?: string }>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);
  const blobStores = useLoad(
    () => (isAdmin ? api.get<BlobStore[]>('/blobstores') : Promise.resolve<BlobStore[]>([])),
    [isAdmin],
  );
  const all = Array.isArray(repositories.data) ? repositories.data : [];
  const groupsOfFormat = all.filter((candidate) => candidate.format === format && kindOf(candidate) === 'group');

  function change(changed: Partial<RepositorySettings>) {
    setSettings((current) => ({ ...current, ...changed }));
    setErrors((current) => {
      const rest = { ...current };
      Object.keys(changed).forEach((key) => delete rest[key as keyof RepositorySettings]);
      return rest;
    });
  }

  async function submit() {
    const nameError = all.some((candidate) => candidate.name === name)
      ? 'There is already a repository with this name.'
      : validateName(name);
    const found = { ...validateSettings(kind, settings, null), ...(nameError ? { name: nameError } : {}) };
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;

    const request: CreateRepositoryRequest = {
      name,
      format,
      type: kind.toUpperCase(),
      online: settings.online,
      blobStoreName,
      attributes: attributesOf(kind, settings),
    };
    setSaving(true);
    try {
      await api.post('/repositories', request);
    } catch (error) {
      const fieldError = error instanceof ApiError ? error.fieldErrors?.name?.[0] : undefined;
      if (fieldError) setErrors({ name: fieldError });
      else setFailure(errorMessage(error, 'The repository could not be created.'));
      setSaving(false);
      return;
    }

    const failed: string[] = [];
    for (const group of groupsOfFormat.filter((candidate) => groups.includes(candidate.name))) {
      try {
        // Asked again, because somebody may have changed the group while this form was open.
        const members = await api.get<string[]>(`/repositories/${group.name}/members`);
        await api.put(
          `/repositories/${group.name}/members`,
          kind === 'hosted' ? [name, ...members] : [...members, name],
        );
      } catch {
        failed.push(group.name);
      }
    }
    if (failed.length > 0) {
      showToast('warning', `Repository "${name}" was created, but could not be added to ${failed.join(', ')}.`);
    } else {
      showToast('success', `Repository "${name}" created`);
    }
    navigate(`/admin/repositories/${name}`, { replace: true });
  }

  return (
    <Page
      narrow
      title="Create Repository"
      badges={
        <>
          <FormatBadge format={format} />
          <TypeBadge type={kind} />
        </>
      }
      back={{ to: '/admin/repositories', label: 'Repositories' }}
      actions={<LinkButton to="/admin/repositories/create">Back to Recipes</LinkButton>}
    >
      <form
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          void submit();
        }}
      >
        <Card>
          <div className="space-y-5">
            {failure && (
              <Notice tone="danger" title="The repository was not created">
                {failure}
              </Notice>
            )}
            <Field
              label="Repository Name"
              hint="Becomes part of the address, and cannot be changed later."
              error={errors.name}
              className="max-w-md"
            >
              {(field) => (
                <TextInput
                  {...field}
                  autoFocus
                  autoComplete="off"
                  spellCheck={false}
                  value={name}
                  placeholder={`e.g. ${format === 'maven2' ? 'maven' : format}-${kind === 'hosted' ? 'internal' : kind === 'proxy' ? 'upstream' : 'all'}`}
                  onChange={(event) => {
                    setName(event.target.value);
                    setErrors((current) => ({ ...current, name: undefined }));
                  }}
                />
              )}
            </Field>
            <SettingsFields
              format={format}
              kind={kind}
              settings={settings}
              onChange={change}
              errors={errors}
              repositories={all}
            />
            {kind !== 'group' && groupsOfFormat.length > 0 && (
              <fieldset className="max-w-xl">
                <legend className="text-sm font-medium text-gray-800">
                  Add to groups <span className="font-normal text-gray-500">(optional)</span>
                </legend>
                <p className="mb-2 text-xs text-gray-500">
                  Everybody who uses the group gets the content of this repository as well. It is searched{' '}
                  {kind === 'hosted' ? 'first' : 'last'}; the order can be changed in the group.
                </p>
                <div className="space-y-1.5">
                  {groupsOfFormat.map((group) => (
                    <Checkbox
                      key={group.name}
                      label={group.name}
                      checked={groups.includes(group.name)}
                      onChange={(event) =>
                        setGroups(
                          event.target.checked
                            ? [...groups, group.name]
                            : groups.filter((candidate) => candidate !== group.name),
                        )
                      }
                    />
                  ))}
                </div>
              </fieldset>
            )}
            {isAdmin ? (
              <Field label="Blob Store" hint="Where the files are kept. Cannot be changed later." className="max-w-md">
                {(field) => (
                  <Select {...field} value={blobStoreName} onChange={(event) => setBlobStoreName(event.target.value)}>
                    {!blobStores.data?.some((store) => store.name === blobStoreName) && (
                      <option value={blobStoreName}>{blobStoreName}</option>
                    )}
                    {blobStores.data?.map((store) => (
                      <option key={store.name} value={store.name}>
                        {store.name} ({store.type.toLowerCase() === 's3' ? 'S3' : 'file'})
                      </option>
                    ))}
                  </Select>
                )}
              </Field>
            ) : (
              <Field
                label="Blob Store"
                className="max-w-md"
                hint="Listing the blob stores needs the administrator role, so this is a field for the name. Leave it as it is unless an administrator gave you another one."
              >
                {(field) => (
                  <TextInput
                    {...field}
                    value={blobStoreName}
                    onChange={(event) => setBlobStoreName(event.target.value)}
                  />
                )}
              </Field>
            )}
          </div>
        </Card>
        <div className="mt-4 flex flex-wrap gap-2">
          <Button type="submit" variant="primary" busy={saving}>
            Create Repository
          </Button>
          <LinkButton to="/admin/repositories">Cancel</LinkButton>
        </div>
      </form>
      <p className="mt-4 text-xs text-gray-500">
        How to use {formatLabel(format)} with the new repository is shown as soon as it exists.
      </p>
    </Page>
  );
}
