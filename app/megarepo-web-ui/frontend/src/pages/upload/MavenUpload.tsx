import { useRef, useState } from 'react';
import Button, { IconButton } from '../../components/Button';
import { Checkbox, Field, TextInput } from '../../components/Field';
import Icon from '../../components/Icon';
import Notice from '../../components/Notice';
import { errorMessage, formatBytes } from '../../lib/format';
import type { Repository } from '../../types/api';
import FilePicker from './FilePicker';
import { coordinatesOf, uploadFile } from './uploadFile';
import type { Uploaded } from './UploadPage';
import UploadProgress from './UploadProgress';

interface MavenFile {
  key: number;
  file: File;
  classifier: string;
  extension: string;
}

interface Coordinates {
  groupId: string;
  artifactId: string;
  version: string;
}

const LABELS: Record<keyof Coordinates, string> = {
  groupId: 'Group ID',
  artifactId: 'Artifact ID',
  version: 'Version',
};

const EMPTY: Coordinates = { groupId: '', artifactId: '', version: '' };

/** The files of one artifact go together in one request: the jar, its sources, its POM. */
export default function MavenUpload({
  repository,
  onUploaded,
}: {
  repository: Repository;
  onUploaded: (uploaded: Uploaded[]) => void;
}) {
  const nextKey = useRef(0);
  const [coordinates, setCoordinates] = useState<Coordinates>(EMPTY);
  const [files, setFiles] = useState<MavenFile[]>([]);
  const [generatePom, setGeneratePom] = useState(true);
  const [errors, setErrors] = useState<Partial<Record<keyof Coordinates | 'files', string>>>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [percent, setPercent] = useState<number | null>(null);
  const uploading = percent !== null;
  const hasPom = files.some((file) => file.extension === 'pom');

  function add(added: File[]) {
    const parsed = added.map((file) => ({ file, ...coordinatesOf(file.name) }));
    setFiles((current) => [
      ...current,
      ...parsed.map(({ file, classifier, extension }) => ({ key: nextKey.current++, file, classifier, extension })),
    ]);
    setErrors((current) => ({ ...current, files: undefined }));
    // What the file name says does not have to be typed. What has been typed stays.
    const named = parsed.find((file) => file.artifactId && !file.classifier) ?? parsed.find((file) => file.artifactId);
    if (named) {
      setCoordinates((current) => ({
        ...current,
        artifactId: current.artifactId || named.artifactId,
        version: current.version || named.version,
      }));
    }
  }

  function change(key: number, changed: Partial<MavenFile>) {
    setFiles((current) => current.map((file) => (file.key === key ? { ...file, ...changed } : file)));
  }

  async function upload() {
    const found: typeof errors = {};
    if (files.length === 0) found.files = 'Choose at least one file.';
    if (!hasPom) {
      for (const key of Object.keys(LABELS) as (keyof Coordinates)[]) {
        if (!coordinates[key].trim()) found[key] = `Enter the ${LABELS[key]}, or add the .pom file that contains it.`;
      }
    }
    const names = files.map((file) => `${file.classifier.trim()}.${file.extension.trim()}`);
    if (new Set(names).size < names.length) {
      found.files = 'Two files have the same classifier and extension, so one would replace the other.';
    }
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;

    const fields = new FormData();
    for (const [key, value] of Object.entries(coordinates)) {
      if (value.trim()) fields.append(key, value.trim());
    }
    if (generatePom && !hasPom) fields.append('generatePom', 'true');
    files.forEach((file, index) => {
      fields.append(`asset${index}`, file.file, file.file.name);
      if (file.extension.trim()) fields.append(`asset${index}.extension`, file.extension.trim());
      if (file.classifier.trim()) fields.append(`asset${index}.classifier`, file.classifier.trim());
    });
    setPercent(0);
    try {
      const result = await uploadFile(repository.name, fields, setPercent);
      const { groupId, artifactId, version } = coordinates;
      onUploaded([
        {
          name: groupId && artifactId && version ? `${groupId}:${artifactId}:${version}` : result.path,
          repository: repository.name,
          componentId: result.componentId,
        },
      ]);
      setFiles([]);
      // The next artifact is often of the same group.
      setCoordinates({ ...EMPTY, groupId });
    } catch (error) {
      setFailure(errorMessage(error, 'The upload failed.'));
    } finally {
      setPercent(null);
    }
  }

  return (
    <form
      noValidate
      className="space-y-4"
      onSubmit={(event) => {
        event.preventDefault();
        void upload();
      }}
    >
      <FilePicker
        onFiles={add}
        hint="All files of one version, such as the jar, its sources and its POM."
        error={errors.files}
        disabled={uploading}
      />
      {files.length > 0 && (
        <ul className="divide-y divide-gray-100 rounded-md border border-gray-200">
          {files.map((file) => (
            <li key={file.key} className="flex flex-wrap items-center gap-x-3 gap-y-2 px-3 py-2">
              <span className="min-w-40 flex-1 break-all text-sm font-medium text-gray-900">{file.file.name}</span>
              <span className="whitespace-nowrap text-xs text-gray-600">{formatBytes(file.file.size)}</span>
              <label className="flex items-center gap-1.5 text-xs text-gray-600">
                Classifier
                <TextInput
                  className="w-28"
                  value={file.classifier}
                  placeholder="none"
                  disabled={uploading}
                  onChange={(event) => change(file.key, { classifier: event.target.value })}
                />
              </label>
              <label className="flex items-center gap-1.5 text-xs text-gray-600">
                Extension
                <TextInput
                  className="w-20"
                  value={file.extension}
                  disabled={uploading}
                  onChange={(event) => change(file.key, { extension: event.target.value })}
                />
              </label>
              <IconButton
                label={`Remove ${file.file.name}`}
                disabled={uploading}
                onClick={() => setFiles((current) => current.filter((candidate) => candidate.key !== file.key))}
              >
                <Icon name="close" size={14} />
              </IconButton>
            </li>
          ))}
        </ul>
      )}
      <div className="grid gap-4 sm:grid-cols-3">
        {(Object.keys(LABELS) as (keyof Coordinates)[]).map((key) => (
          <Field key={key} label={LABELS[key]} error={errors[key]} optional={hasPom}>
            {(field) => (
              <TextInput
                {...field}
                value={coordinates[key]}
                spellCheck={false}
                disabled={uploading}
                onChange={(event) => {
                  setCoordinates((current) => ({ ...current, [key]: event.target.value }));
                  setErrors((current) => ({ ...current, [key]: undefined }));
                }}
              />
            )}
          </Field>
        ))}
      </div>
      <Checkbox
        label="Generate POM"
        hint={
          hasPom
            ? 'Not needed, a POM is among the files. Coordinates left empty are read from it.'
            : 'A minimal one, without dependencies. Without a POM, Maven warns at every use.'
        }
        checked={generatePom && !hasPom}
        disabled={uploading || hasPom}
        onChange={(event) => setGeneratePom(event.target.checked)}
      />
      {failure && (
        <Notice tone="danger" title="The upload was refused">
          {failure}
        </Notice>
      )}
      {percent !== null && <UploadProgress percent={percent} name={coordinates.artifactId || files[0]?.file.name || ''} />}
      <Button type="submit" variant="primary" busy={uploading}>
        Upload artifact
      </Button>
    </form>
  );
}
