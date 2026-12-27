import { useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import Dialog from '../../components/Dialog';
import { Field, Select } from '../../components/Field';
import Loadable from '../../components/Loadable';
import { formatBytes, formatCount } from '../../lib/format';
import { kindOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import type { CleanupPolicyXO, CleanupPreviewResponse, Repository } from '../../types/api';
import PreviewFiles from './PreviewFiles';

/** What a policy would delete right now, starting with the repository it applies to. */
export default function PreviewDialog({
  policy,
  repositories,
  onClose,
}: {
  policy: CleanupPolicyXO;
  repositories: Repository[];
  onClose: () => void;
}) {
  const applied = policy.repositories ?? [];
  const choices = repositories
    .filter((repository) => kindOf(repository) !== 'group' && (!policy.format || repository.format === policy.format))
    .sort((a, b) => Number(applied.includes(b.name)) - Number(applied.includes(a.name)) || a.name.localeCompare(b.name));
  const [chosen, setRepository] = useState('');
  const repository = chosen || (choices[0]?.name ?? '');
  const preview = useLoad(
    () =>
      repository
        ? api.post<CleanupPreviewResponse>(
            `/cleanup-policies/${encodeURIComponent(policy.name)}/preview?repository=${encodeURIComponent(repository)}`,
          )
        : Promise.resolve({ assetsToDelete: [], totalSize: 0, count: 0 }),
    [policy.name, repository],
  );

  return (
    <Dialog
      title={`What ${policy.name} would delete`}
      description="Nothing is deleted here."
      width="lg"
      onClose={onClose}
      footer={<Button onClick={onClose}>Close preview</Button>}
    >
      <Field label="Repository" className="mb-4 max-w-md">
        {(field) => (
          <Select {...field} value={repository} onChange={(event) => setRepository(event.target.value)}>
            {choices.map((choice) => (
              <option key={choice.name} value={choice.name}>
                {choice.name}
                {applied.includes(choice.name) ? '' : ' (policy does not apply here)'}
              </option>
            ))}
          </Select>
        )}
      </Field>
      <Loadable source={preview} what="the preview">
        {(result) =>
          result.count === 0 ? (
            <p className="text-sm text-gray-700">Nothing in {repository} matches this policy.</p>
          ) : (
            <>
              <p className="mb-2 text-sm font-medium text-gray-900">
                {formatCount(result.count, 'file')}, {formatBytes(result.totalSize)}
              </p>
              <PreviewFiles result={result} />
            </>
          )
        }
      </Loadable>
    </Dialog>
  );
}
