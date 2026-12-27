import { useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import { Field, TextArea } from '../../components/Field';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { NetworkSettings } from '../../types/api';

type ListName = 'allowedPrivateNetworks' | 'trustedProxies' | 'approvedHttpProxies';

const LISTS: { name: ListName; label: string; placeholder: string; help: string }[] = [
  {
    name: 'allowedPrivateNetworks',
    label: 'Allowed private networks',
    placeholder: '10.1.0.0/16',
    help:
      'Private networks proxy repositories may fetch from. Public addresses are always allowed. This machine, its local link and the metadata services of cloud providers never are.',
  },
  {
    name: 'trustedProxies',
    label: 'Trusted reverse proxies',
    placeholder: '10.0.0.5',
    help:
      'Servers in front of MegaRepo whose X-Forwarded-* headers count. They tell the address of a client, and the one MegaRepo is reached at.',
  },
  {
    name: 'approvedHttpProxies',
    label: 'Approved HTTP proxies of single repositories',
    placeholder: 'cntlm.corp.example.com:3128',
    help: 'Only for an HTTP proxy in the settings of a repository that is on this machine or in no allowed network.',
  },
];

/** One entry per line, as the lists are kept short enough to be read. */
function lines(text: string): string[] {
  return text
    .split(/[\n,]/)
    .map((line) => line.trim())
    .filter((line) => line !== '');
}

/** Where MegaRepo may connect to, and whom it believes. */
export default function NetworkSettingsCard() {
  const settings = useLoad(() => api.get<NetworkSettings>('/system/network'), []);
  return (
    <Card title="Networks">
      <Loadable source={settings} what="the network settings">
        {(data) => <NetworkForm settings={data} onSaved={settings.setData} />}
      </Loadable>
    </Card>
  );
}

function asText(settings: NetworkSettings): Record<ListName, string> {
  return {
    allowedPrivateNetworks: settings.allowedPrivateNetworks.join('\n'),
    trustedProxies: settings.trustedProxies.join('\n'),
    approvedHttpProxies: settings.approvedHttpProxies.join('\n'),
  };
}

function NetworkForm({ settings, onSaved }: { settings: NetworkSettings; onSaved: (settings: NetworkSettings) => void }) {
  const { showToast } = useToast();
  const [form, setForm] = useState(() => asText(settings));
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  async function save() {
    // Only what was edited: lists can grow on the server while this page is open.
    const changed = Object.fromEntries(
      LISTS.filter(({ name }) => lines(form[name]).join() !== settings[name].join()).map(({ name }) => [
        name,
        lines(form[name]),
      ]),
    );
    setSaving(true);
    setFailure(null);
    try {
      const saved = await api.put<NetworkSettings>('/system/network', changed);
      onSaved(saved);
      setForm(asText(saved));
      showToast('success', 'Network settings saved');
    } catch (error) {
      setFailure(errorMessage(error, 'The settings could not be saved.'));
    } finally {
      setSaving(false);
    }
  }

  const configured: Partial<Record<ListName, string[]>> = {
    allowedPrivateNetworks: settings.configuredPrivateNetworks,
    trustedProxies: settings.configuredTrustedProxies,
  };

  return (
    <form
      noValidate
      className="space-y-5"
      onSubmit={(event) => {
        event.preventDefault();
        void save();
      }}
    >
      {failure && (
        <Notice tone="danger" title="The networks were not saved">
          {failure}
        </Notice>
      )}
      {settings.ignoredProxies.length > 0 && (
        <Notice tone="warning">
          X-Forwarded-* headers are ignored from {settings.ignoredProxies.join(', ')}. If one of these is your reverse
          proxy, add it to the trusted ones.
        </Notice>
      )}
      {LISTS.map(({ name, label, placeholder, help }) => (
        <Field
          key={name}
          label={label}
          hint={`${help} One entry per line.${configured[name]?.length ? ` From the deployment: ${configured[name].join(', ')}.` : ''}`}
          className="max-w-xl"
        >
          {(field) => (
            <TextArea
              {...field}
              className="w-full font-mono"
              rows={Math.max(2, form[name].split('\n').length)}
              value={form[name]}
              placeholder={placeholder}
              spellCheck={false}
              onChange={(event) => setForm({ ...form, [name]: event.target.value })}
            />
          )}
        </Field>
      ))}
      <Button type="submit" busy={saving}>
        Save Networks
      </Button>
    </form>
  );
}
