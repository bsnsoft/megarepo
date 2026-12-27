import { useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { api } from '../../api/client';
import Button, { LinkButton } from '../../components/Button';
import FormatBadge from '../../components/FormatBadge';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import TypeBadge from '../../components/TypeBadge';
import { errorMessage } from '../../lib/format';
import { kindOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import type { Repository } from '../../types/api';
import {
  attributesOf,
  settingsOf,
  storedCredentialsOf,
  validateSettings,
  type RepositorySettings,
  type SettingsErrors,
} from './repositorySettings';
import SettingsFields from './SettingsFields';

export default function RepositoryEditPage() {
  const { name = '' } = useParams<{ name: string }>();
  const repository = useLoad(() => api.get<Repository>(`/repositories/${name}`), [name]);
  return (
    <Page
      narrow
      title={`Edit Repository: ${name}`}
      badges={
        repository.data && (
          <>
            <FormatBadge format={repository.data.format} />
            <TypeBadge type={repository.data.type} />
          </>
        )
      }
      back={{ to: `/admin/repositories/${name}`, label: name }}
    >
      <Loadable source={repository} what="the repository">
        {(data) => <EditForm key={data.name} repository={data} />}
      </Loadable>
    </Page>
  );
}

function EditForm({ repository }: { repository: Repository }) {
  const navigate = useNavigate();
  const { showToast } = useToast();
  const kind = kindOf(repository);
  const stored = kind === 'proxy' ? storedCredentialsOf(repository) : null;
  const [settings, setSettings] = useState<RepositorySettings>(() => settingsOf(repository));
  const [errors, setErrors] = useState<SettingsErrors>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const repositories = useLoad(
    () => (kind === 'group' ? api.get<Repository[]>('/repositories') : Promise.resolve<Repository[]>([])),
    [kind],
  );

  async function submit() {
    const found = validateSettings(kind, settings, stored);
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;
    setSaving(true);
    try {
      await api.put(`/repositories/${repository.name}`, {
        online: settings.online,
        attributes: attributesOf(kind, settings, repository.attributes, stored),
      });
      showToast('success', `Repository "${repository.name}" updated`);
      navigate(`/admin/repositories/${repository.name}`, { replace: true });
    } catch (error) {
      setFailure(errorMessage(error, 'The changes could not be saved.'));
      setSaving(false);
    }
  }

  return (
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
            <Notice tone="danger" title="The changes were not saved">
              {failure}
            </Notice>
          )}
          {repositories.error && (
            <Notice tone="warning" title="The list of repositories could not be loaded">
              {repositories.error} You can remove and reorder members, but not add any.
            </Notice>
          )}
          <SettingsFields
            format={repository.format}
            kind={kind}
            settings={settings}
            onChange={(changed) => setSettings((current) => ({ ...current, ...changed }))}
            errors={errors}
            stored={stored}
            repositories={repositories.data ?? []}
          />
        </div>
      </Card>
      <div className="mt-4 flex flex-wrap gap-2">
        <Button type="submit" variant="primary" busy={saving}>
          Save Changes
        </Button>
        <LinkButton to={`/admin/repositories/${repository.name}`}>Cancel</LinkButton>
      </div>
    </form>
  );
}
