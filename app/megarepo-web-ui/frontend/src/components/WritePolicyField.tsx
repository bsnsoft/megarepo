import type { WritePolicy } from '../types/api';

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

/** Whether uploads to a hosted repository may replace what it holds. */
export default function WritePolicyField({
  value,
  onChange,
}: {
  value: WritePolicy;
  onChange: (value: WritePolicy) => void;
}) {
  return (
    <div className="mb-5">
      <label htmlFor="write-policy" className="block text-sm font-medium text-gray-700 mb-1.5">
        Write Policy
      </label>
      <select
        id="write-policy"
        value={value}
        onChange={(e) => onChange(e.target.value as WritePolicy)}
        aria-describedby="write-policy-description"
        className="w-full max-w-sm px-3 py-2 border border-gray-300 rounded-md text-sm text-gray-700 bg-white focus:outline-none focus:border-blue-600 focus:ring-1 focus:ring-blue-600 transition-colors"
      >
        {OPTIONS.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
      <span id="write-policy-description" className="text-xs text-gray-500 mt-1 block max-w-lg">
        {OPTIONS.find((option) => option.value === value)?.description}
      </span>
    </div>
  );
}
