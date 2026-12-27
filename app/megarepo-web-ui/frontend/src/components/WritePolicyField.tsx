import type { WritePolicy } from '../types/api';
import { Field, Select } from './Field';

const OPTIONS: { value: WritePolicy; label: string; description: string }[] = [
  {
    value: 'ALLOW_ONCE',
    label: 'Disable redeploy',
    description:
      'A stored artifact is never replaced; to upload it again, delete it first. Maven snapshots and metadata, npm dist-tags and deprecations can still change.',
  },
  {
    value: 'ALLOW',
    label: 'Allow redeploy',
    description: 'An upload replaces an artifact that is already stored. NuGet versions are never replaced.',
  },
  {
    value: 'DENY',
    label: 'Read-only',
    description: 'Uploads are refused. Downloads and deletions are not affected.',
  },
];

/** The policy the server gives a new hosted repository; mirrors WritePolicy.defaultFor. */
export function defaultWritePolicy(format: string): WritePolicy {
  return ['maven2', 'npm', 'pypi', 'nuget'].includes(format) ? 'ALLOW_ONCE' : 'ALLOW';
}

export function writePolicyLabel(policy: string): string {
  return OPTIONS.find((option) => option.value === policy)?.label ?? policy;
}

/** Whether uploads to a hosted repository may replace what it holds. */
export default function WritePolicyField({
  value,
  onChange,
}: {
  value: WritePolicy;
  onChange: (value: WritePolicy) => void;
}) {
  return (
    <Field label="Write Policy" hint={OPTIONS.find((option) => option.value === value)?.description} className="max-w-md">
      {(field) => (
        <Select {...field} value={value} onChange={(event) => onChange(event.target.value as WritePolicy)}>
          {OPTIONS.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </Select>
      )}
    </Field>
  );
}
