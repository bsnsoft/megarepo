import { useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import { Checkbox } from '../../components/Field';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { AnonymousAccessSettings } from '../../types/api';

export default function AnonymousAccessPage() {
  const settings = useLoad(() => api.get<AnonymousAccessSettings>('/security/anonymous'), []);
  return (
    <Page narrow title="Anonymous Access" description="Whether anybody can download without an account.">
      <Loadable source={settings} what="the settings">
        {(data) => <Settings settings={data} onSaved={settings.setData} />}
      </Loadable>
    </Page>
  );
}

function Settings({
  settings,
  onSaved,
}: {
  settings: AnonymousAccessSettings;
  onSaved: (settings: AnonymousAccessSettings) => void;
}) {
  const { showToast } = useToast();
  const [enabled, setEnabled] = useState(settings.enabled);
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  async function save() {
    setSaving(true);
    setFailure(null);
    try {
      // User and realm are names Nexus uses. MegaRepo keeps them as they are and does nothing with them.
      const saved = { ...settings, enabled };
      await api.put('/security/anonymous', saved);
      onSaved(saved);
      showToast('success', `Anonymous access is ${enabled ? 'on' : 'off'}`);
    } catch (error) {
      setFailure(errorMessage(error, 'The settings could not be saved.'));
    } finally {
      setSaving(false);
    }
  }

  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        void save();
      }}
    >
      <Card>
        <div className="space-y-4">
          {failure && (
            <Notice tone="danger" title="The settings were not saved">
              {failure}
            </Notice>
          )}
          <Checkbox
            label="Allow downloads without an account"
            hint="Everybody who can reach this server can then read every repository. Uploading, deleting and this web interface always need an account."
            checked={enabled}
            onChange={(event) => setEnabled(event.target.checked)}
          />
          {settings.enabled && !enabled && (
            <Notice tone="warning" title="Builds without a login will fail">
              Maven, npm, pip, NuGet and Docker need credentials from then on. Make sure that build servers have them
              before you save.
            </Notice>
          )}
        </div>
      </Card>
      <div className="mt-4">
        <Button type="submit" variant="primary" busy={saving} disabled={enabled === settings.enabled}>
          Save Settings
        </Button>
      </div>
    </form>
  );
}
