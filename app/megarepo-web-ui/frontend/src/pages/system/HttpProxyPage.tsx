import { useState } from 'react';
import { api } from '../../api/client';
import Badge from '../../components/Badge';
import Button from '../../components/Button';
import { Checkbox, Field, TextInput } from '../../components/Field';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { OutboundProxySettings } from '../../types/api';
import NetworkSettingsCard from './NetworkSettingsCard';

export default function HttpProxyPage() {
  const settings = useLoad(() => api.get<OutboundProxySettings>('/system/http-proxy'), []);
  return (
    <Page
      narrow
      title="HTTP Proxy"
      description="The way out: everything MegaRepo fetches (upstreams, vulnerability feeds, new S3 blob stores) can go through the forward proxy of your network."
      badges={
        settings.data && (
          <Badge variant={settings.data.source === 'database' ? 'primary' : 'default'}>
            {settings.data.source === 'database' ? 'Managed in UI' : 'Using environment defaults'}
          </Badge>
        )
      }
    >
      <div className="space-y-6">
        <Loadable source={settings} what="the proxy settings">
          {(data) => <ProxyForm settings={data} onSaved={settings.setData} />}
        </Loadable>
        <NetworkSettingsCard />
      </div>
    </Page>
  );
}

function ProxyForm({
  settings,
  onSaved,
}: {
  settings: OutboundProxySettings;
  onSaved: (settings: OutboundProxySettings) => void;
}) {
  const { showToast } = useToast();
  const [enabled, setEnabled] = useState(settings.enabled);
  const [host, setHost] = useState(settings.host ?? '');
  const [port, setPort] = useState(String(settings.port || 3128));
  const [username, setUsername] = useState(settings.username ?? '');
  const [password, setPassword] = useState('');
  const [nonProxyHosts, setNonProxyHosts] = useState(settings.nonProxyHosts ?? '');
  const [errors, setErrors] = useState<{ host?: string; port?: string }>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  async function save() {
    const found: typeof errors = {};
    if (enabled && !host.trim()) found.host = 'Enter the host of the proxy.';
    const number = Number(port);
    if (!Number.isInteger(number) || number < 1 || number > 65535) found.port = 'Enter a number from 1 to 65535.';
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;

    setSaving(true);
    try {
      const saved = await api.put<OutboundProxySettings>('/system/http-proxy', {
        enabled,
        host: host.trim() || null,
        port: number,
        username: username.trim() || null,
        // Only send a password if the user typed one; blank keeps the stored one.
        password: password || null,
        passwordSet: false,
        nonProxyHosts: nonProxyHosts.trim() || null,
        configured: true,
        source: 'database',
      });
      setPassword('');
      onSaved(saved);
      showToast('success', 'Proxy settings saved');
    } catch (error) {
      setFailure(errorMessage(error, 'The settings could not be saved.'));
    } finally {
      setSaving(false);
    }
  }

  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault();
        void save();
      }}
    >
      <Card>
        <div className="space-y-5">
          {failure && (
            <Notice tone="danger" title="The settings were not saved">
              {failure}
            </Notice>
          )}
          <Checkbox
            label="Route outgoing connections through a forward proxy"
            checked={enabled}
            onChange={(event) => setEnabled(event.target.checked)}
          />
          <div className="flex flex-wrap gap-4">
            <Field label="Host" error={errors.host} className="w-full sm:w-80">
              {(field) => (
                <TextInput
                  {...field}
                  value={host}
                  placeholder="proxy.corp.example.com"
                  disabled={!enabled}
                  onChange={(event) => setHost(event.target.value)}
                />
              )}
            </Field>
            <Field label="Port" error={errors.port}>
              {(field) => (
                <TextInput
                  {...field}
                  inputMode="numeric"
                  className="w-24"
                  value={port}
                  disabled={!enabled}
                  onChange={(event) => setPort(event.target.value)}
                />
              )}
            </Field>
          </div>
          <div className="grid max-w-xl gap-4 sm:grid-cols-2">
            <Field label="Username" optional>
              {(field) => (
                <TextInput
                  {...field}
                  value={username}
                  autoComplete="off"
                  disabled={!enabled}
                  onChange={(event) => setUsername(event.target.value)}
                />
              )}
            </Field>
            <Field
              label="Password"
              optional
              hint={settings.passwordSet ? 'A password is stored. Leave the field blank to keep it.' : undefined}
            >
              {(field) => (
                <TextInput
                  {...field}
                  type="password"
                  value={password}
                  autoComplete="new-password"
                  placeholder={settings.passwordSet ? '•••••••• (unchanged)' : undefined}
                  disabled={!enabled}
                  onChange={(event) => setPassword(event.target.value)}
                />
              )}
            </Field>
          </div>
          <Field
            label="Non-proxy hosts"
            optional
            className="max-w-xl"
            hint="Hosts to reach directly, separated by commas. * stands for any characters, as in *.internal.example.com."
          >
            {(field) => (
              <TextInput
                {...field}
                value={nonProxyHosts}
                placeholder="localhost, *.internal.example.com"
                disabled={!enabled}
                onChange={(event) => setNonProxyHosts(event.target.value)}
              />
            )}
          </Field>
          {settings.source !== 'database' && (
            <Notice>
              At the moment the settings of the deployment apply (megarepo.outbound-proxy, from Helm or the
              environment). What you save here replaces them at once, without a restart.
            </Notice>
          )}
        </div>
      </Card>
      <div className="mt-4">
        <Button type="submit" variant="primary" busy={saving}>
          Save Changes
        </Button>
      </div>
    </form>
  );
}
