import { useState } from 'react';
import { api } from '../../api/client';
import Button from '../../components/Button';
import Dialog from '../../components/Dialog';
import { Checkbox, Field, Select, TextInput } from '../../components/Field';
import Notice from '../../components/Notice';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { describeSchedule, SCHEDULES, TASK_TYPES, taskTypeLabel } from '../../lib/tasks';
import type { TaskXO } from '../../types/api';

const CUSTOM = 'custom';
const CREATABLE = TASK_TYPES.filter((type) => type.create);

export default function TaskDialog({
  task,
  onClose,
  onSaved,
}: {
  /** Left out to create one. */
  task?: TaskXO;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { showToast } = useToast();
  const [name, setName] = useState(task?.name ?? '');
  const [type, setType] = useState(task?.type ?? CREATABLE[0].value);
  const [cron, setCron] = useState(task ? (task.cronExpression ?? '') : '0 0 3 * * ?');
  const [custom, setCustom] = useState(() => !SCHEDULES.some((schedule) => schedule.cron === cron));
  const [enabled, setEnabled] = useState(task?.enabled ?? true);
  const [nameError, setNameError] = useState<string | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const words = describeSchedule(cron.trim());

  async function save() {
    // The type says enough if nothing else comes to mind.
    const chosenName = name.trim() || (task ? '' : taskTypeLabel(type));
    setNameError(chosenName ? null : 'Enter a name.');
    setFailure(null);
    if (!chosenName) return;
    const body = { name: chosenName, type, cronExpression: cron.trim() || null, enabled };
    setSaving(true);
    try {
      if (task) await api.put(`/tasks/${task.id}`, body);
      else await api.post('/tasks', body);
      showToast('success', task ? `Task "${chosenName}" saved` : `Task "${chosenName}" created`);
      onSaved();
    } catch (error) {
      setFailure(errorMessage(error, 'The task could not be saved.'));
      setSaving(false);
    }
  }

  return (
    <Dialog
      title={task ? `Edit Task: ${task.name}` : 'Create Task'}
      busy={saving}
      onClose={onClose}
      onSubmit={() => void save()}
      footer={
        <>
          <Button onClick={onClose} disabled={saving}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" busy={saving}>
            {task ? 'Save Task' : 'Create Task'}
          </Button>
        </>
      }
    >
      <div className="space-y-4">
        {failure && (
          <Notice tone="danger" title="The task was not saved">
            {failure}
          </Notice>
        )}
        {task ? (
          <p className="text-sm text-gray-700">
            <strong className="font-semibold">{taskTypeLabel(type)}.</strong>{' '}
            {TASK_TYPES.find((candidate) => candidate.value === type)?.description}
          </p>
        ) : (
          <Field label="Type" hint={TASK_TYPES.find((candidate) => candidate.value === type)?.description}>
            {(field) => (
              <Select {...field} value={type} onChange={(event) => setType(event.target.value)}>
                {CREATABLE.map((candidate) => (
                  <option key={candidate.value} value={candidate.value}>
                    {candidate.label}
                  </option>
                ))}
              </Select>
            )}
          </Field>
        )}
        <Field label="Name" error={nameError} optional={!task}>
          {(field) => (
            <TextInput
              {...field}
              value={name}
              placeholder={task ? undefined : taskTypeLabel(type)}
              onChange={(event) => setName(event.target.value)}
            />
          )}
        </Field>
        <Field label="Schedule" hint={custom ? undefined : 'In the time zone of the server.'}>
          {(field) => (
            <Select
              {...field}
              value={custom ? CUSTOM : cron}
              onChange={(event) => {
                setCustom(event.target.value === CUSTOM);
                if (event.target.value !== CUSTOM) setCron(event.target.value);
              }}
            >
              {SCHEDULES.map((schedule) => (
                <option key={schedule.cron} value={schedule.cron}>
                  {schedule.label}
                </option>
              ))}
              <option value={CUSTOM}>Cron expression</option>
            </Select>
          )}
        </Field>
        {custom && (
          <Field
            label="Cron expression"
            hint="Second, minute, hour, day of month, month, day of week, in the time zone of the server. 0 30 2 * * ? is every day at 02:30."
          >
            {(field) => (
              <span className="flex flex-wrap items-center gap-3">
                <TextInput
                  {...field}
                  className="w-48 font-mono"
                  spellCheck={false}
                  value={cron}
                  onChange={(event) => setCron(event.target.value)}
                />
                {words !== cron.trim() && <span className="text-sm text-gray-700">{words}</span>}
              </span>
            )}
          </Field>
        )}
        <Checkbox
          label="Enabled"
          hint="A disabled task does not run by itself. It can still be started by hand."
          checked={enabled}
          onChange={(event) => setEnabled(event.target.checked)}
        />
      </div>
    </Dialog>
  );
}
