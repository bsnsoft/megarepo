import { useState } from 'react';
import { api } from '../api/client';
import { errorMessage, formatCount } from '../lib/format';
import Button from './Button';
import Dialog from './Dialog';
import { controlClass, Field } from './Field';
import FormatBadge from './FormatBadge';
import Notice from './Notice';
import Tabs from './Tabs';
import { useToast } from './Toast';
import TypeBadge from './TypeBadge';

interface ImportPresetDialogProps {
  open: boolean;
  onClose: () => void;
  onImported: () => void;
}

interface ImportResult {
  created: string[];
  skipped: string[];
}

type InputMode = 'preset' | 'file' | 'paste';

const PRESETS: Record<string, { label: string; description: string; yaml: string }> = {
  default: {
    label: 'Default (18 repos)',
    description: 'Maven, npm, PyPI, NuGet, Raw, and Docker repositories with proxy, hosted, and group configurations.',
    yaml: `# MegaRepo Default Repository Setup
repositories:
  # Maven
  - name: maven-central
    format: maven2
    type: PROXY
    remoteUrl: https://repo1.maven.org/maven2/
  - name: maven-releases
    format: maven2
    type: HOSTED
  - name: maven-snapshots
    format: maven2
    type: HOSTED
  - name: maven-public
    format: maven2
    type: GROUP
    members: [maven-central, maven-releases, maven-snapshots]

  # npm
  - name: npm-proxy
    format: npm
    type: PROXY
    remoteUrl: https://registry.npmjs.org/
  - name: npm-hosted
    format: npm
    type: HOSTED
  - name: npm-public
    format: npm
    type: GROUP
    members: [npm-proxy, npm-hosted]

  # PyPI
  - name: pypi-proxy
    format: pypi
    type: PROXY
    remoteUrl: https://pypi.org/simple/
  - name: pypi-hosted
    format: pypi
    type: HOSTED
  - name: pypi-public
    format: pypi
    type: GROUP
    members: [pypi-proxy, pypi-hosted]

  # NuGet
  - name: nuget-proxy
    format: nuget
    type: PROXY
    remoteUrl: https://api.nuget.org/v3/index.json
  - name: nuget-hosted
    format: nuget
    type: HOSTED
  - name: nuget-public
    format: nuget
    type: GROUP
    members: [nuget-proxy, nuget-hosted]

  # Raw
  - name: raw-hosted
    format: raw
    type: HOSTED

  # Docker
  - name: docker-hosted
    format: docker
    type: HOSTED
  - name: docker-hub-proxy
    format: docker
    type: PROXY
    remoteUrl: https://registry-1.docker.io/
  - name: docker-public
    format: docker
    type: GROUP
    members: [docker-hub-proxy, docker-hosted]`,
  },
  java: {
    label: 'Java Team (Maven only)',
    description: 'Maven Central proxy, hosted releases/snapshots, and a public group.',
    yaml: `# MegaRepo Java Team Setup
repositories:
  - name: maven-central
    format: maven2
    type: PROXY
    remoteUrl: https://repo1.maven.org/maven2/
  - name: maven-releases
    format: maven2
    type: HOSTED
  - name: maven-snapshots
    format: maven2
    type: HOSTED
  - name: maven-public
    format: maven2
    type: GROUP
    members: [maven-central, maven-releases, maven-snapshots]`,
  },
  python: {
    label: 'Python Team (PyPI only)',
    description: 'PyPI proxy, hosted repository, and a public group.',
    yaml: `# MegaRepo Python Team Setup
repositories:
  - name: pypi-proxy
    format: pypi
    type: PROXY
    remoteUrl: https://pypi.org/simple/
  - name: pypi-hosted
    format: pypi
    type: HOSTED
  - name: pypi-public
    format: pypi
    type: GROUP
    members: [pypi-proxy, pypi-hosted]`,
  },
};

function parseRepoNames(yaml: string): { name: string; format: string; type: string }[] {
  const repos: { name: string; format: string; type: string }[] = [];
  const lines = yaml.split('\n');
  let current: Partial<{ name: string; format: string; type: string }> = {};

  for (const line of lines) {
    const trimmed = line.trim();
    if (trimmed.startsWith('- name:')) {
      if (current.name) repos.push(current as { name: string; format: string; type: string });
      current = { name: trimmed.replace('- name:', '').trim() };
    } else if (trimmed.startsWith('format:') && current.name) {
      current.format = trimmed.replace('format:', '').trim();
    } else if (trimmed.startsWith('type:') && current.name) {
      current.type = trimmed.replace('type:', '').trim();
    }
  }
  if (current.name) repos.push(current as { name: string; format: string; type: string });
  return repos;
}

const MODES: { id: InputMode; label: string }[] = [
  { id: 'preset', label: 'Built-in Preset' },
  { id: 'file', label: 'Upload YAML' },
  { id: 'paste', label: 'Paste YAML' },
];

export default function ImportPresetDialog({ open, ...props }: ImportPresetDialogProps) {
  return open ? <OpenDialog {...props} /> : null;
}

function OpenDialog({ onClose, onImported }: Omit<ImportPresetDialogProps, 'open'>) {
  const { showToast } = useToast();
  const [mode, setMode] = useState<InputMode>('preset');
  const [selectedPreset, setSelectedPreset] = useState<string>('default');
  const [pastedYaml, setPastedYaml] = useState('');
  const [file, setFile] = useState<{ name: string; yaml: string } | null>(null);
  const [installing, setInstalling] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  const yaml = { preset: PRESETS[selectedPreset]?.yaml ?? '', file: file?.yaml ?? '', paste: pastedYaml }[mode];
  const preview = parseRepoNames(yaml);

  async function install() {
    if (!yaml.trim()) {
      setFailure(mode === 'file' ? 'Choose a file first.' : 'Paste the YAML first.');
      return;
    }
    setInstalling(true);
    setFailure(null);
    try {
      const { created, skipped } = await api.postText<ImportResult>('/admin/import-repos', yaml, 'text/yaml');
      showToast(
        created.length > 0 ? 'success' : 'info',
        `${formatCount(created.length, 'repository', 'repositories')} created${skipped.length > 0 ? `, ${skipped.length} already existed and stay as they are` : ''}`,
      );
      onImported();
      onClose();
    } catch (error) {
      setFailure(errorMessage(error, 'The import failed.'));
      setInstalling(false);
    }
  }

  const content = {
    preset: (
      <fieldset className="space-y-2">
        <legend className="sr-only">Preset</legend>
        {Object.entries(PRESETS).map(([key, preset]) => (
          <label
            key={key}
            className={`flex cursor-pointer items-start gap-3 rounded-md border p-3 ${
              selectedPreset === key ? 'border-blue-600 bg-blue-50' : 'border-gray-200 hover:border-gray-400'
            }`}
          >
            <input
              type="radio"
              name="preset"
              checked={selectedPreset === key}
              onChange={() => setSelectedPreset(key)}
              className="mt-0.5 accent-blue-600"
            />
            <span>
              <span className="block text-sm font-medium text-gray-900">{preset.label}</span>
              <span className="block text-xs text-gray-600">{preset.description}</span>
            </span>
          </label>
        ))}
      </fieldset>
    ),
    file: (
      <Field label="YAML file" hint={file ? `${file.name} is loaded.` : 'As written by Export YAML.'}>
        {(field) => (
          <input
            {...field}
            type="file"
            accept=".yml,.yaml"
            className="block text-sm text-gray-700 file:mr-3 file:rounded-md file:border file:border-solid file:border-gray-300 file:bg-white file:px-3 file:py-1.5 file:text-sm file:font-medium"
            onChange={(event) => {
              const chosen = event.target.files?.[0];
              if (chosen) void chosen.text().then((text) => setFile({ name: chosen.name, yaml: text }));
            }}
          />
        )}
      </Field>
    ),
    paste: (
      <Field label="YAML">
        {(field) => (
          <textarea
            {...field}
            className={`${controlClass()} h-44 w-full resize-y font-mono text-xs`}
            spellCheck={false}
            placeholder={`repositories:\n  - name: my-repo\n    format: maven2\n    type: HOSTED`}
            value={pastedYaml}
            onChange={(event) => setPastedYaml(event.target.value)}
          />
        )}
      </Field>
    ),
  };

  return (
    <Dialog
      title="Import Repository Preset"
      description="Creates several repositories at once. Those that already exist are not changed."
      busy={installing}
      onClose={onClose}
      onSubmit={() => void install()}
      footer={
        <>
          <Button onClick={onClose} disabled={installing}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={installing}>
            Create {preview.length > 0 ? formatCount(preview.length, 'repository', 'repositories') : 'repositories'}
          </Button>
        </>
      }
    >
      {failure && (
        <Notice tone="danger" title="Nothing was imported" className="mb-4">
          {failure}
        </Notice>
      )}
      <Tabs
        label="Source"
        active={mode}
        onChange={(id) => setMode(id as InputMode)}
        tabs={MODES.map(({ id, label }) => ({ id, label, content: content[id] }))}
      />
      {preview.length > 0 && (
        <div className="mt-4">
          <h3 className="mb-1.5 text-sm font-semibold text-gray-900">
            {formatCount(preview.length, 'repository', 'repositories')}
          </h3>
          <ul className="max-h-48 divide-y divide-gray-100 overflow-y-auto rounded-md border border-gray-200">
            {preview.map((repository) => (
              <li key={repository.name} className="flex items-center gap-2 px-3 py-1.5 text-sm">
                <span className="min-w-0 flex-1 break-all font-medium text-gray-900">{repository.name}</span>
                {repository.format && <FormatBadge format={repository.format} />}
                {repository.type && <TypeBadge type={repository.type} />}
              </li>
            ))}
          </ul>
        </div>
      )}
    </Dialog>
  );
}
