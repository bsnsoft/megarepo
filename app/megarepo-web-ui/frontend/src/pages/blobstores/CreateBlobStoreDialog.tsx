import { useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import Dialog from '../../components/Dialog';
import { Field, Select, TextInput } from '../../components/Field';
import Notice from '../../components/Notice';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';

const EMPTY = { name: '', path: '', bucket: '', region: 'us-east-1', accessKeyId: '', secretAccessKey: '', endpoint: '', prefix: '' };
type Form = typeof EMPTY;
type Errors = Partial<Record<keyof Form, string>>;

/** The same rule as on the server. */
function nameError(name: string): string | undefined {
  if (!name) return 'Enter a name.';
  if (!/^[a-zA-Z0-9][a-zA-Z0-9._-]*$/.test(name)) {
    return 'Use letters, digits, dots, hyphens and underscores only, and start with a letter or digit.';
  }
  return name.length < 2 || name.length > 100 ? 'The name must have 2 to 100 characters.' : undefined;
}

export default function CreateBlobStoreDialog({ onClose, onCreated }: { onClose: () => void; onCreated: () => void }) {
  const { showToast } = useToast();
  const [type, setType] = useState<'file' | 's3'>('file');
  const [form, setForm] = useState<Form>(EMPTY);
  const [errors, setErrors] = useState<Errors>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  async function create() {
    const found: Errors = {};
    const wrongName = nameError(form.name);
    if (wrongName) found.name = wrongName;
    if (type === 's3') {
      if (!form.bucket.trim()) found.bucket = 'Enter the bucket.';
      if (!form.region.trim()) found.region = 'Enter the region.';
      if (!form.accessKeyId.trim()) found.accessKeyId = 'Enter the access key ID.';
      if (!form.secretAccessKey) found.secretAccessKey = 'Enter the secret access key.';
    }
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;

    setSaving(true);
    try {
      if (type === 'file') {
        await api.post('/blobstores/file', { name: form.name, path: form.path.trim() || `data/blobs/${form.name}` });
      } else {
        await api.post('/blobstores/s3', {
          name: form.name,
          bucket: form.bucket.trim(),
          region: form.region.trim(),
          accessKeyId: form.accessKeyId.trim(),
          secretAccessKey: form.secretAccessKey,
          endpoint: form.endpoint.trim() || undefined,
          prefix: form.prefix.trim() || undefined,
        });
      }
      showToast('success', `Blob store "${form.name}" created`);
      onCreated();
    } catch (error) {
      setFailure(errorMessage(error, 'The blob store could not be created.'));
      setSaving(false);
    }
  }

  const field = (key: keyof Form, label: string, options: { hint?: string; optional?: boolean; password?: boolean; placeholder?: string } = {}) => (
    <Field label={label} hint={options.hint} optional={options.optional} error={errors[key]}>
      {(control) => (
        <TextInput
          {...control}
          type={options.password ? 'password' : 'text'}
          autoComplete={options.password ? 'new-password' : 'off'}
          spellCheck={false}
          placeholder={options.placeholder}
          value={form[key]}
          onChange={(event) => {
            setForm({ ...form, [key]: event.target.value });
            setErrors({ ...errors, [key]: undefined });
          }}
        />
      )}
    </Field>
  );

  return (
    <Dialog
      title="Create Blob Store"
      busy={saving}
      onClose={onClose}
      onSubmit={() => void create()}
      footer={
        <>
          <Button onClick={onClose} disabled={saving}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={saving}>
            Create Blob Store
          </Button>
        </>
      }
    >
      <div className="space-y-4">
        {failure && (
          <Notice tone="danger" title="The blob store was not created">
            {failure}
          </Notice>
        )}
        {field('name', 'Name')}
        <Field label="Type">
          {(control) => (
            <Select {...control} value={type} onChange={(event) => setType(event.target.value as 'file' | 's3')}>
              <option value="file">File: a directory on the server</option>
              <option value="s3">S3: a bucket at Amazon or a compatible service</option>
            </Select>
          )}
        </Field>
        {type === 'file' ? (
          field('path', 'Path', {
            optional: true,
            placeholder: `data/blobs/${form.name || 'NAME'}`,
            hint: 'On the server. In a container it has to be on a volume, or the files are gone after the next update.',
          })
        ) : (
          <>
            <div className="grid gap-4 sm:grid-cols-2">
              {field('bucket', 'Bucket')}
              {field('region', 'Region')}
            </div>
            {field('accessKeyId', 'Access Key ID')}
            {field('secretAccessKey', 'Secret Access Key', { password: true })}
            <div className="grid gap-4 sm:grid-cols-2">
              {field('endpoint', 'Endpoint', { optional: true, placeholder: 'https://s3.example.com', hint: 'For services other than Amazon.' })}
              {field('prefix', 'Prefix', { optional: true, placeholder: 'megarepo/', hint: 'Put in front of every key.' })}
            </div>
          </>
        )}
      </div>
    </Dialog>
  );
}
