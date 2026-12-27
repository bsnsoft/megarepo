import { useCallback, useEffect, useState } from 'react';
import { api } from '../../api/client';
import { useToast } from '../../components/Toast';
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
  const { showToast } = useToast();
  const [settings, setSettings] = useState<NetworkSettings | null>(null);
  const [form, setForm] = useState<Record<ListName, string> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const show = useCallback((data: NetworkSettings) => {
    setSettings(data);
    setForm({
      allowedPrivateNetworks: data.allowedPrivateNetworks.join('\n'),
      trustedProxies: data.trustedProxies.join('\n'),
      approvedHttpProxies: data.approvedHttpProxies.join('\n'),
    });
  }, []);

  useEffect(() => {
    api
      .get<NetworkSettings>('/system/network')
      .then(show)
      .catch((err) => setError(err instanceof Error ? err.message : 'Failed to load network settings'));
  }, [show]);

  async function handleSave() {
    if (!form || !settings) return;
    // Only what was edited: lists can grow on the server while this page is open.
    const changed = Object.fromEntries(
      LISTS.filter(({ name }) => lines(form[name]).join() !== settings[name].join()).map(({ name }) => [
        name,
        lines(form[name]),
      ]),
    );
    setSaving(true);
    try {
      show(await api.put<NetworkSettings>('/system/network', changed));
      showToast('success', 'Network settings saved');
    } catch (err: unknown) {
      showToast('error', err instanceof Error ? err.message : 'Failed to save network settings');
    } finally {
      setSaving(false);
    }
  }

  const configured: Partial<Record<ListName, string[]>> = {
    allowedPrivateNetworks: settings?.configuredPrivateNetworks,
    trustedProxies: settings?.configuredTrustedProxies,
  };

  return (
    <div className="bg-white rounded-lg border border-gray-200 overflow-hidden">
      <div className="px-6 py-4 bg-gray-50 border-b border-gray-200">
        <h2 className="text-sm font-semibold text-gray-700">Networks</h2>
      </div>
      <div className="p-6 space-y-5">
        {error && <p className="text-sm text-red-700">{error}</p>}
        {settings && settings.ignoredProxies.length > 0 && (
          <div className="rounded-md bg-amber-50 border border-amber-200 px-4 py-3 text-[13px] text-amber-900">
            X-Forwarded-* headers are ignored from {settings.ignoredProxies.join(', ')}. If one of these is your
            reverse proxy, add it to the trusted ones.
          </div>
        )}
        {form &&
          LISTS.map(({ name, label, placeholder, help }) => (
            <div key={name}>
              <label htmlFor={name} className="block text-sm font-medium text-gray-700 mb-1.5">
                {label}
              </label>
              <textarea
                id={name}
                rows={Math.max(2, form[name].split('\n').length)}
                value={form[name]}
                onChange={(e) => setForm({ ...form, [name]: e.target.value })}
                placeholder={placeholder}
                aria-describedby={`${name}-help`}
                className="w-full px-3 py-2 border border-gray-300 rounded-md text-sm font-mono text-gray-700 bg-white placeholder:text-gray-400 focus:outline-none focus:border-blue-600 focus:ring-1 focus:ring-blue-600"
              />
              <p id={`${name}-help`} className="text-xs text-gray-500 mt-1">
                {help} One entry per line.
                {(configured[name]?.length ?? 0) > 0 && ` From the deployment: ${configured[name]?.join(', ')}.`}
              </p>
            </div>
          ))}
        {form && (
          <div className="flex justify-end pt-1">
            <button
              type="button"
              className="inline-flex items-center px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white text-sm font-medium rounded-md transition-colors disabled:opacity-50 disabled:cursor-not-allowed"
              onClick={handleSave}
              disabled={saving}
            >
              {saving ? 'Saving...' : 'Save Networks'}
            </button>
          </div>
        )}
      </div>
    </div>
  );
}
