import { useRef, useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import Dialog from '../../components/Dialog';
import { Checkbox, Field, Select, TextInput } from '../../components/Field';
import Notice from '../../components/Notice';
import { useToast } from '../../components/Toast';
import { errorMessage, formatBytes, formatCount } from '../../lib/format';
import { FORMATS, formatLabel, kindOf } from '../../lib/formats';
import type {
  CleanupPolicyXO,
  CleanupPreviewResponse,
  CreateCleanupPolicyRequest,
  Repository,
} from '../../types/api';
import {
  criteriaToForm,
  describeCriteria,
  formToCriteria,
  NO_CRITERIA,
  TEMPLATES,
  validateCriteria,
  type CriteriaForm,
} from './cleanupPolicy';
import PreviewFiles from './PreviewFiles';

type Errors = Partial<Record<keyof CriteriaForm | 'name' | 'criteria', string>>;

type Preview = { repository: string; result?: CleanupPreviewResponse; error?: string }[];

export default function PolicyDialog({
  policy,
  repositories,
  onClose,
  onSaved,
}: {
  /** Left out to create one. */
  policy?: CleanupPolicyXO;
  repositories: Repository[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const { showToast } = useToast();
  const [name, setName] = useState(policy?.name ?? '');
  const [format, setFormat] = useState(policy?.format ?? '');
  const [notes, setNotes] = useState(policy?.notes ?? '');
  const [form, setForm] = useState<CriteriaForm>(() => (policy ? criteriaToForm(policy.criteria) : NO_CRITERIA));
  const [applied, setApplied] = useState<string[]>(policy?.repositories ?? []);
  const [errors, setErrors] = useState<Errors>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const latestPreview = useRef(0);

  const selectable = repositories
    .filter((repository) => kindOf(repository) !== 'group' && (!format || repository.format === format))
    .sort((a, b) => a.name.localeCompare(b.name));
  // Those of another format are left out when saving, as the server would refuse them.
  const chosen = applied.filter((repository) => selectable.some((candidate) => candidate.name === repository));
  const summary = describeCriteria(formToCriteria(form));
  const formatOf = (repository: string) => selectable.find((candidate) => candidate.name === repository)?.format;

  function change(changed: Partial<CriteriaForm>) {
    setForm((current) => ({ ...current, ...changed }));
    setErrors({});
    forgetPreview();
  }

  /** It was for other criteria or repositories. */
  function forgetPreview() {
    latestPreview.current++;
    setPreview(null);
    setPreviewing(false);
  }

  function criteriaErrors(): Errors {
    const found: Errors = { ...validateCriteria(form) };
    if (Object.keys(formToCriteria(form)).length === 0) {
      found.criteria = 'Fill in at least one criterion. Without any, the policy would not know what to delete.';
    }
    return found;
  }

  async function showPreview() {
    const found = criteriaErrors();
    setErrors(found);
    if (Object.keys(found).length > 0) return;
    const run = ++latestPreview.current;
    setPreviewing(true);
    const criteria = formToCriteria(form);
    const results = await Promise.all(
      chosen.map(async (repository): Promise<Preview[number]> => {
        try {
          const query = new URLSearchParams({ repository });
          return {
            repository,
            result: await api.post<CleanupPreviewResponse>(`/cleanup-policies/preview?${query}`, { criteria }),
          };
        } catch (error) {
          return { repository, error: errorMessage(error, 'No answer') };
        }
      }),
    );
    if (run !== latestPreview.current) return;
    setPreview(results);
    setPreviewing(false);
  }

  async function save() {
    const criteria = formToCriteria(form);
    const found = criteriaErrors();
    if (!name.trim()) found.name = 'Enter a name.';
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;

    const request: CreateCleanupPolicyRequest = {
      name: name.trim(),
      format: format || null,
      notes: notes.trim() || null,
      criteria,
      repositories: chosen,
    };
    setSaving(true);
    try {
      if (policy) await api.put(`/cleanup-policies/${encodeURIComponent(policy.name)}`, request);
      else await api.post('/cleanup-policies', request);
      showToast('success', `Policy "${request.name}" ${policy ? 'updated' : 'created'}`);
      onSaved();
    } catch (error) {
      setFailure(errorMessage(error, 'The policy could not be saved.'));
      setSaving(false);
    }
  }

  const numberField = (
    key: 'lastBlobUpdated' | 'lastDownloaded' | 'retainNVersions',
    label: string,
    unit: string,
    hint?: string,
  ) => (
    <Field label={label} error={errors[key]} hint={hint}>
      {(field) => (
        <span className="flex items-center gap-2 text-sm text-gray-700">
          <TextInput
            {...field}
            inputMode="numeric"
            className="w-24"
            value={form[key]}
            onChange={(event) => change({ [key]: event.target.value })}
          />
          {unit}
        </span>
      )}
    </Field>
  );

  return (
    <Dialog
      title={policy ? `Edit Policy: ${policy.name}` : 'Create Cleanup Policy'}
      width="lg"
      busy={saving}
      onClose={onClose}
      onSubmit={() => void save()}
      footer={
        <>
          <Button onClick={onClose} disabled={saving}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={saving}>
            {policy ? 'Update Policy' : 'Create Policy'}
          </Button>
        </>
      }
    >
      <div className="space-y-5">
        {failure && (
          <Notice tone="danger" title="The policy was not saved">
            {failure}
          </Notice>
        )}
        {!!policy?.unknownCriteria?.length && (
          <Notice tone="warning" title="This policy deletes nothing at the moment">
            It has criteria this version does not know: {policy.unknownCriteria.join(', ')}. Saving replaces them with
            what is filled in below.
          </Notice>
        )}
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Policy Name" error={errors.name}>
            {(field) => (
              <TextInput
                {...field}
                value={name}
                disabled={!!policy}
                onChange={(event) => {
                  setName(event.target.value);
                  setErrors({});
                }}
              />
            )}
          </Field>
          <Field label="Format">
            {(field) => (
              <Select
                {...field}
                value={format}
                onChange={(event) => {
                  setFormat(event.target.value);
                  forgetPreview();
                }}
              >
                <option value="">All formats</option>
                {FORMATS.map((candidate) => (
                  <option key={candidate.value} value={candidate.value}>
                    {candidate.label}
                  </option>
                ))}
              </Select>
            )}
          </Field>
        </div>

        <fieldset>
          <legend className="text-sm font-semibold text-gray-900">What it deletes</legend>
          <p className="mb-3 text-xs text-gray-500">A file is deleted if everything filled in here applies to it.</p>
          <div className="mb-4 flex flex-wrap items-center gap-1.5">
            <span className="text-xs text-gray-600">Start from:</span>
            {TEMPLATES.map((template) => (
              <Button
                key={template.label}
                size="sm"
                onClick={() => change({ ...NO_CRITERIA, ...template.criteria })}
              >
                {template.label}
              </Button>
            ))}
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            {numberField('lastBlobUpdated', 'Not updated for', 'days')}
            {numberField('lastDownloaded', 'Not downloaded for', 'days')}
            {numberField(
              'retainNVersions',
              'Not among the newest',
              'versions',
              // Its tags are not linked to a component, so the server has nothing to count.
              format === 'docker' || (!format && chosen.some((name) => formatOf(name) === 'docker'))
                ? 'Selects nothing in Docker repositories. Go by the dates there.'
                : undefined,
            )}
            <Field label="Kind of version">
              {(field) => (
                <Select
                  {...field}
                  value={form.releaseType}
                  onChange={(event) => change({ releaseType: event.target.value })}
                >
                  <option value="">Any</option>
                  <option value="RELEASES">Releases only</option>
                  <option value="PRERELEASES">Pre-releases only</option>
                </Select>
              )}
            </Field>
          </div>
          <Field
            label="Path"
            optional
            className="mt-4"
            error={errors.regex}
            hint="A regular expression for the whole path, such as com/example/.* or .*-SNAPSHOT/.*"
          >
            {(field) => (
              <TextInput
                {...field}
                className="w-full font-mono"
                spellCheck={false}
                value={form.regex}
                onChange={(event) => change({ regex: event.target.value })}
              />
            )}
          </Field>
          {errors.criteria && (
            <p role="alert" className="mt-3 text-sm text-red-700">
              {errors.criteria}
            </p>
          )}
          {summary && (
            <p className="mt-3 rounded-md bg-gray-100 px-3 py-2 text-sm text-gray-800">
              <strong className="font-semibold">Will be deleted:</strong> {summary}.
            </p>
          )}
        </fieldset>

        <fieldset>
          <legend className="text-sm font-semibold text-gray-900">Where it applies</legend>
          <p className="mb-2 text-xs text-gray-500">
            The task Repository cleanup deletes in the repositories chosen here, and nowhere else.
          </p>
          {selectable.length === 0 ? (
            <p className="text-sm text-gray-700">
              There is no hosted or proxy repository{format ? ` for ${formatLabel(format)}` : ''}.
            </p>
          ) : (
            <div className="grid max-h-52 gap-x-4 gap-y-1.5 overflow-y-auto rounded-md border border-gray-200 p-3 sm:grid-cols-2">
              {selectable.map((repository) => (
                <Checkbox
                  key={repository.name}
                  label={`${repository.name} (${kindOf(repository)})`}
                  checked={applied.includes(repository.name)}
                  onChange={(event) => {
                    setApplied(
                      event.target.checked
                        ? [...applied, repository.name]
                        : applied.filter((candidate) => candidate !== repository.name),
                    );
                    forgetPreview();
                  }}
                />
              ))}
            </div>
          )}
          {selectable.length > 0 && chosen.length === 0 && (
            <p className="mt-2 text-sm text-gray-700">Without a repository the policy deletes nothing.</p>
          )}
          {chosen.length > 0 && (
            <div className="mt-3 space-y-2">
              <Button busy={previewing} onClick={() => void showPreview()}>
                {previewing ? 'Looking for files' : 'Show what it would delete now'}
              </Button>
              <div aria-live="polite" className="space-y-2">
                {preview?.map(({ repository, result, error }) =>
                  result && result.count > 0 ? (
                    <details key={repository} className="rounded-md border border-gray-200">
                      <summary className="cursor-pointer px-3 py-2 text-sm text-gray-900">
                        <strong className="font-semibold">{repository}:</strong> {formatCount(result.count, 'file')},{' '}
                        {formatBytes(result.totalSize)}
                      </summary>
                      <div className="border-t border-gray-200 p-3">
                        <PreviewFiles result={result} />
                      </div>
                    </details>
                  ) : (
                    <p key={repository} className={`text-sm ${error ? 'text-red-700' : 'text-gray-700'}`}>
                      <strong className="font-semibold">{repository}:</strong> {error ?? 'nothing'}
                    </p>
                  ),
                )}
              </div>
            </div>
          )}
        </fieldset>

        <Field label="Notes" optional>
          {(field) => <TextInput {...field} value={notes} onChange={(event) => setNotes(event.target.value)} />}
        </Field>
      </div>
    </Dialog>
  );
}
