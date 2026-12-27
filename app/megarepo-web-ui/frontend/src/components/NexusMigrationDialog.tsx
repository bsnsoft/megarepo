import { useState } from 'react';
import { api } from '../api/client';
import { errorMessage, formatCount } from '../lib/format';
import Button from './Button';
import Dialog from './Dialog';
import { Field, TextInput } from './Field';
import FormatBadge from './FormatBadge';
import Notice from './Notice';
import TypeBadge from './TypeBadge';

interface RepoPreview {
  name: string;
  format: string;
  type: string;
  remoteUrl: string | null;
  groupMembers: string[] | null;
  alreadyExists: boolean;
}

interface SkippedRepo {
  name: string;
  format: string;
  type: string;
  reason: string;
}

interface MigrationPreview {
  importable: RepoPreview[];
  skipped: SkippedRepo[];
}

interface MigrationResult {
  created: number;
  skippedExisting: number;
  skippedUnsupported: number;
  errors: string[];
}

interface NexusMigrationDialogProps {
  open: boolean;
  onClose: () => void;
  onComplete: () => void;
}

type Step = 'credentials' | 'preview' | 'executing' | 'done';

export default function NexusMigrationDialog({ open, ...props }: NexusMigrationDialogProps) {
  return open ? <OpenDialog {...props} /> : null;
}

function OpenDialog({ onClose, onComplete }: Omit<NexusMigrationDialogProps, 'open'>) {
  const [step, setStep] = useState<Step>('credentials');
  const [nexusUrl, setNexusUrl] = useState('');
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [missing, setMissing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [preview, setPreview] = useState<MigrationPreview | null>(null);
  const [result, setResult] = useState<MigrationResult | null>(null);
  const [connecting, setConnecting] = useState(false);
  const busy = connecting || step === 'executing';
  const added = preview?.importable.filter((repository) => !repository.alreadyExists) ?? [];
  const existing = preview?.importable.filter((repository) => repository.alreadyExists) ?? [];

  async function connect() {
    setMissing(true);
    setError(null);
    if (!nexusUrl.trim() || !username.trim() || !password) return;
    setConnecting(true);
    try {
      setPreview(
        await api.post<MigrationPreview>('/admin/migrate/nexus/preview', { nexusUrl, username, password }),
      );
      setStep('preview');
    } catch (reason) {
      setError(errorMessage(reason, 'Nexus could not be reached.'));
    } finally {
      setConnecting(false);
    }
  }

  async function execute() {
    setStep('executing');
    setError(null);
    try {
      setResult(await api.post<MigrationResult>('/admin/migrate/nexus/execute', { nexusUrl, username, password }));
      setStep('done');
      onComplete();
    } catch (reason) {
      setError(errorMessage(reason, 'The import failed.'));
      setStep('preview');
    }
  }

  const required = (value: string, message: string) => (missing && !value.trim() ? message : null);

  return (
    <Dialog
      title="Bootstrap from Nexus"
      description="Creates the repositories of a running Nexus here. Artifacts are not copied."
      width="lg"
      busy={busy}
      onClose={onClose}
      onSubmit={
        step === 'credentials' ? () => void connect() : step === 'preview' && added.length > 0 ? () => void execute() : undefined
      }
      footer={
        <>
          {step === 'credentials' && (
            <>
              <Button onClick={onClose} disabled={busy}>
                Cancel
              </Button>
              <Button type="submit" variant="primary" busy={connecting}>
                Show repositories
              </Button>
            </>
          )}
          {(step === 'preview' || step === 'executing') && (
            <>
              <Button onClick={() => setStep('credentials')} disabled={busy}>
                Back
              </Button>
              {added.length > 0 && (
                <Button type="submit" variant="primary" busy={step === 'executing'}>
                  Import {formatCount(added.length, 'repository', 'repositories')}
                </Button>
              )}
            </>
          )}
          {step === 'done' && (
            <Button variant="primary" onClick={onClose}>
              Close
            </Button>
          )}
        </>
      }
    >
      <div className="space-y-4">
        {error && (
          <Notice tone="danger" title={step === 'credentials' ? 'Nexus did not answer as expected' : 'The import failed'}>
            {error}
          </Notice>
        )}
        {step === 'credentials' && (
          <>
            <Field label="Nexus URL" error={required(nexusUrl, 'Enter the address of Nexus.')}>
              {(field) => (
                <TextInput
                  {...field}
                  type="url"
                  placeholder="https://nexus.example.com"
                  value={nexusUrl}
                  onChange={(event) => setNexusUrl(event.target.value)}
                />
              )}
            </Field>
            <div className="grid gap-4 sm:grid-cols-2">
              <Field label="Username" error={required(username, 'Enter an administrator of Nexus.')}>
                {(field) => (
                  <TextInput
                    {...field}
                    autoComplete="off"
                    value={username}
                    onChange={(event) => setUsername(event.target.value)}
                  />
                )}
              </Field>
              <Field label="Password" error={required(password, 'Enter the password.')}>
                {(field) => (
                  <TextInput
                    {...field}
                    type="password"
                    autoComplete="off"
                    value={password}
                    onChange={(event) => setPassword(event.target.value)}
                  />
                )}
              </Field>
            </div>
            <p className="text-xs text-gray-600">The login is only used to read the settings. It is not stored.</p>
          </>
        )}
        {(step === 'preview' || step === 'executing') && preview && (
          <>
            {added.length > 0 ? (
              <div className="overflow-x-auto rounded-md border border-gray-200">
                <table className="w-full text-sm">
                  <thead>
                    <tr className="bg-gray-50 text-left text-xs font-semibold text-gray-600">
                      <th scope="col" className="px-3 py-2">
                        Name
                      </th>
                      <th scope="col" className="px-3 py-2">
                        Format
                      </th>
                      <th scope="col" className="px-3 py-2">
                        Type
                      </th>
                      <th scope="col" className="px-3 py-2">
                        Details
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    {added.map((repository) => (
                      <tr key={repository.name} className="border-t border-gray-100">
                        <td className="px-3 py-1.5 font-medium text-gray-900">{repository.name}</td>
                        <td className="px-3 py-1.5">
                          <FormatBadge format={repository.format} />
                        </td>
                        <td className="px-3 py-1.5">
                          <TypeBadge type={repository.type} />
                        </td>
                        <td className="break-all px-3 py-1.5 text-xs text-gray-700">
                          {repository.remoteUrl ?? repository.groupMembers?.join(', ')}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            ) : (
              <Notice>There is nothing to import: all supported repositories already exist here.</Notice>
            )}
            {added.length > 0 && existing.length > 0 && (
              <Notice title={`${formatCount(existing.length, 'repository', 'repositories')} already exist and stay as they are`}>
                {existing.map((repository) => repository.name).join(', ')}
              </Notice>
            )}
            {preview.skipped.length > 0 && (
              <Notice
                tone="warning"
                title={`${formatCount(preview.skipped.length, 'repository', 'repositories')} cannot be imported`}
              >
                <ul>
                  {preview.skipped.map((repository) => (
                    <li key={repository.name}>
                      {repository.name} ({repository.format}): {repository.reason}
                    </li>
                  ))}
                </ul>
              </Notice>
            )}
          </>
        )}
        {step === 'done' && result && (
          <>
            <Notice
              tone={result.created > 0 ? 'success' : 'info'}
              title={`${formatCount(result.created, 'repository', 'repositories')} created`}
            >
              {result.skippedExisting > 0 && <p>{result.skippedExisting} already existed.</p>}
              {result.skippedUnsupported > 0 && <p>{result.skippedUnsupported} have a format MegaRepo does not support.</p>}
              <p>The migration guide describes how to copy the artifacts.</p>
            </Notice>
            {result.errors.length > 0 && (
              <Notice tone="danger" title="Not everything could be created">
                <ul>
                  {result.errors.map((message) => (
                    <li key={message}>{message}</li>
                  ))}
                </ul>
              </Notice>
            )}
          </>
        )}
      </div>
    </Dialog>
  );
}
