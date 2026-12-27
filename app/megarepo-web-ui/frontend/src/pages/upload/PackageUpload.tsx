import { useRef, useState } from 'react';
import Button, { IconButton } from '../../components/Button';
import { Field, TextInput } from '../../components/Field';
import Icon from '../../components/Icon';
import { errorMessage, formatBytes, formatCount } from '../../lib/format';
import type { Repository } from '../../types/api';
import FilePicker from './FilePicker';
import { uploadFile } from './uploadFile';
import type { Uploaded } from './UploadPage';
import UploadProgress from './UploadProgress';

const KINDS: Record<string, { accept?: string; pattern?: RegExp; hint: string; wrong?: string }> = {
  npm: {
    accept: '.tgz,.gz',
    pattern: /\.(tgz|tar\.gz)$/i,
    hint: 'Tarballs from npm pack (.tgz). Name and version are read from them.',
    wrong: 'is no npm tarball (.tgz)',
  },
  nuget: {
    accept: '.nupkg',
    pattern: /\.nupkg$/i,
    hint: 'Packages from dotnet pack (.nupkg). Id and version are read from them.',
    wrong: 'is no NuGet package (.nupkg)',
  },
  pypi: {
    accept: '.whl,.gz,.zip',
    pattern: /\.(whl|tar\.gz|zip)$/i,
    hint: 'Wheels and source distributions (.whl, .tar.gz). Name and version are taken from the file name.',
    wrong: 'is no Python distribution (.whl, .tar.gz)',
  },
  raw: { hint: 'Files of any kind.' },
};

interface Item {
  key: number;
  file: File;
  /** Name in the repository. Only raw repositories let one choose it. */
  name: string;
  error: string | null;
}

/** Formats in which every file is complete in itself, so each one is a request of its own. */
export default function PackageUpload({
  repository,
  onUploaded,
}: {
  repository: Repository;
  onUploaded: (uploaded: Uploaded[]) => void;
}) {
  const isRaw = repository.format === 'raw';
  const kind = KINDS[repository.format] ?? KINDS.raw;
  const nextKey = useRef(0);
  const [items, setItems] = useState<Item[]>([]);
  const [directory, setDirectory] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [progress, setProgress] = useState<{ name: string; percent: number } | null>(null);

  function add(files: File[]) {
    const wrong = files.filter((file) => kind.pattern && !kind.pattern.test(file.name));
    setError(wrong.length > 0 ? `${wrong.map((file) => file.name).join(', ')} ${kind.wrong}.` : null);
    const added = files
      .filter((file) => !wrong.includes(file))
      .map((file) => ({ key: nextKey.current++, file, name: file.name, error: null }));
    setItems((current) => [...current, ...added]);
  }

  function change(key: number, changed: Partial<Item>) {
    setItems((current) => current.map((item) => (item.key === key ? { ...item, ...changed } : item)));
  }

  const pathOf = (item: Item) => [directory, item.name].join('/').split('/').filter((part) => part.trim()).join('/');

  async function upload() {
    if (items.length === 0) {
      setError('Choose at least one file.');
      return;
    }
    setError(null);
    const uploaded: Uploaded[] = [];
    for (const item of items) {
      const name = isRaw ? pathOf(item) : item.file.name;
      if (!name) {
        change(item.key, { error: 'Enter a name for the file.' });
        continue;
      }
      change(item.key, { error: null });
      setProgress({ name, percent: 0 });
      const fields = new FormData();
      fields.append('file', item.file, item.file.name);
      if (isRaw) fields.append('path', name);
      try {
        const result = await uploadFile(repository.name, fields, (percent) => setProgress({ name, percent }));
        uploaded.push({ name, repository: repository.name, componentId: result.componentId });
        // Those that failed stay, to be tried again.
        setItems((current) => current.filter((candidate) => candidate.key !== item.key));
      } catch (reason) {
        change(item.key, { error: errorMessage(reason, 'The upload failed.') });
      }
    }
    setProgress(null);
    onUploaded(uploaded);
  }

  const uploading = progress !== null;
  return (
    <form
      noValidate
      className="space-y-4"
      onSubmit={(event) => {
        event.preventDefault();
        void upload();
      }}
    >
      {isRaw && (
        <Field label="Directory" optional className="max-w-md" hint="Such as tools/1.2. It is created if it does not exist.">
          {(field) => (
            <TextInput
              {...field}
              value={directory}
              disabled={uploading}
              onChange={(event) => setDirectory(event.target.value)}
            />
          )}
        </Field>
      )}
      <FilePicker onFiles={add} accept={kind.accept} hint={kind.hint} error={error} disabled={uploading} />
      {items.length > 0 && (
        <ul className="divide-y divide-gray-100 rounded-md border border-gray-200">
          {items.map((item) => (
            <li key={item.key} className="px-3 py-2">
              <div className="flex items-center gap-3">
                {isRaw ? (
                  <TextInput
                    aria-label={`Name of ${item.file.name} in the repository`}
                    className="min-w-0 flex-1"
                    value={item.name}
                    disabled={uploading}
                    onChange={(event) => change(item.key, { name: event.target.value, error: null })}
                  />
                ) : (
                  <span className="min-w-0 flex-1 break-all text-sm font-medium text-gray-900">{item.file.name}</span>
                )}
                <span className="whitespace-nowrap text-xs text-gray-600">{formatBytes(item.file.size)}</span>
                <IconButton
                  label={`Remove ${item.file.name}`}
                  disabled={uploading}
                  onClick={() => setItems((current) => current.filter((candidate) => candidate.key !== item.key))}
                >
                  <Icon name="close" size={14} />
                </IconButton>
              </div>
              {isRaw && directory.trim() !== '' && (
                <p className="mt-1 break-all font-mono text-xs text-gray-600">{pathOf(item)}</p>
              )}
              {item.error && (
                <p role="alert" className="mt-1 text-sm text-red-700">
                  {item.error}
                </p>
              )}
            </li>
          ))}
        </ul>
      )}
      {progress && <UploadProgress {...progress} />}
      <Button type="submit" variant="primary" busy={uploading}>
        {items.length > 1 ? `Upload ${formatCount(items.length, 'file')}` : 'Upload file'}
      </Button>
    </form>
  );
}
