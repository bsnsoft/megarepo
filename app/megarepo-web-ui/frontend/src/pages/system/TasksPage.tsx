import { useEffect, useState } from 'react';
import { api, ApiError } from '../../api/client';
import Badge from '../../components/Badge';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import DataTable, { type Column } from '../../components/DataTable';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage, formatCount, formatDateTime, formatRelative } from '../../lib/format';
import { describeSchedule, hasFailed, TASK_TYPES, taskTypeLabel } from '../../lib/tasks';
import { useLoad } from '../../lib/useLoad';
import type { TaskXO } from '../../types/api';
import TaskDialog from './TaskDialog';

const POLL_INTERVAL_MS = 3000;

type Open = { dialog: 'create' } | { dialog: 'edit' | 'stop' | 'delete'; task: TaskXO };

export default function TasksPage() {
  const { showToast } = useToast();
  /** The server returns them in no particular order, and it changes while a task runs. */
  const tasks = useLoad(
    async () => [...(await api.get<TaskXO[]>('/tasks'))].sort((a, b) => a.name.localeCompare(b.name)),
    [],
  );
  const [open, setOpen] = useState<Open | null>(null);
  const { reload } = tasks;

  // Tasks run in the background: follow them until all have ended.
  const anyActive = (tasks.data ?? []).some((task) => task.currentState !== 'WAITING');
  useEffect(() => {
    if (!anyActive) return;
    const timer = setInterval(() => void reload(), POLL_INTERVAL_MS);
    return () => clearInterval(timer);
  }, [anyActive, reload]);

  async function run(task: TaskXO) {
    try {
      await api.post(`/tasks/${task.id}/run`);
      showToast('success', `Task "${task.name}" started`);
    } catch (error) {
      const running = error instanceof ApiError && error.isConflict;
      showToast('error', running ? 'This task is already running' : errorMessage(error, 'Failed to run task'));
    }
    await reload();
  }

  async function stop(task: TaskXO) {
    try {
      await api.post(`/tasks/${task.id}/stop`);
      showToast('success', `Task "${task.name}" is stopping`);
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to stop task'));
    }
    setOpen(null);
    await reload();
  }

  async function remove(task: TaskXO) {
    try {
      await api.delete(`/tasks/${task.id}`);
      showToast('success', `Task "${task.name}" deleted`);
      setOpen(null);
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to delete task'));
    }
    await reload();
  }

  const failed = (tasks.data ?? []).filter(hasFailed);

  const columns: Column<TaskXO>[] = [
    {
      key: 'name',
      label: 'Name',
      sortable: true,
      wrap: true,
      width: '30%',
      text: (task) => `${task.name} ${taskTypeLabel(task.type)} ${task.type}`,
      render: (task) => (
        <>
          <span className="font-medium text-gray-950">{task.name}</span>
          <span
            className="block text-xs text-gray-600"
            title={TASK_TYPES.find((type) => type.value === task.type)?.description}
          >
            {taskTypeLabel(task.type)}
          </span>
        </>
      ),
    },
    {
      key: 'cronExpression',
      label: 'Schedule',
      text: (task) => describeSchedule(task.cronExpression),
      render: (task) => (
        <span title={task.cronExpression || undefined}>
          {describeSchedule(task.cronExpression)}
          {!task.enabled ? (
            <span className="block text-xs text-gray-600">Disabled</span>
          ) : (
            // Versions before 0.12 accepted anything here.
            task.cronExpression &&
            !task.nextRun &&
            task.currentState === 'WAITING' && (
              <span className="block text-xs text-red-700">Not a valid schedule, never runs</span>
            )
          )}
        </span>
      ),
    },
    {
      key: 'lastRun',
      label: 'Last run',
      sortable: true,
      sortType: 'date',
      wrap: true,
      text: (task) => `${task.lastRunResult ?? ''} ${task.message ?? ''}`,
      render: (task) => <LastRun task={task} />,
    },
    {
      key: 'nextRun',
      label: 'Next run',
      sortable: true,
      sortType: 'date',
      text: () => '',
      render: (task) =>
        task.enabled && task.nextRun ? (
          <span title={formatDateTime(task.nextRun)}>{formatRelative(task.nextRun)}</span>
        ) : (
          '–'
        ),
    },
    {
      key: '_actions',
      label: '',
      text: () => '',
      render: (task) => (
        <span className="flex justify-end gap-1.5">
          <Button
            size="sm"
            aria-label={`Run ${task.name}`}
            disabled={task.currentState !== 'WAITING'}
            onClick={() => void run(task)}
          >
            Run
          </Button>
          {task.currentState === 'RUNNING' && (
            <Button size="sm" aria-label={`Stop ${task.name}`} onClick={() => setOpen({ dialog: 'stop', task })}>
              Stop
            </Button>
          )}
          <Button
            size="sm"
            aria-label={`Edit ${task.name}`}
            disabled={task.currentState !== 'WAITING'}
            onClick={() => setOpen({ dialog: 'edit', task })}
          >
            Edit
          </Button>
          <Button
            size="sm"
            variant="danger"
            aria-label={`Delete ${task.name}`}
            disabled={task.currentState !== 'WAITING'}
            onClick={() => setOpen({ dialog: 'delete', task })}
          >
            Delete
          </Button>
        </span>
      ),
    },
  ];

  return (
    <Page
      title="Tasks"
      description="Maintenance that runs in the background, by schedule or when you start it."
      actions={
        <Button variant="primary" onClick={() => setOpen({ dialog: 'create' })}>
          Create Task
        </Button>
      }
    >
      <div className="space-y-4">
        {failed.length > 0 && (
          <Notice tone="danger" title={`${formatCount(failed.length, 'task')} failed at the last run`}>
            <ul className="space-y-1">
              {failed.map((task) => (
                <li key={task.id}>
                  <strong className="font-semibold">{task.name}</strong> ({formatDateTime(task.lastRun)}):{' '}
                  {task.message || 'no reason given, see the log of the server'}
                </li>
              ))}
            </ul>
          </Notice>
        )}
        <Card padded={false}>
          <Loadable source={tasks} what="tasks">
            {(data) => (
              <DataTable
                columns={columns}
                data={data}
                keyField="id"
                searchPlaceholder="Filter tasks"
                emptyMessage="No tasks configured"
              />
            )}
          </Loadable>
        </Card>
      </div>

      {(open?.dialog === 'create' || open?.dialog === 'edit') && (
        <TaskDialog
          task={open.dialog === 'edit' ? open.task : undefined}
          onClose={() => setOpen(null)}
          onSaved={() => {
            setOpen(null);
            void reload();
          }}
        />
      )}
      {/* Confirmation: what the run has done so far stays done, and the rest waits for the next one. */}
      {open?.dialog === 'stop' && (
        <ConfirmDialog
          open
          title={`Stop ${open.task.name}?`}
          message={<p>What it has done so far is kept. The next run starts from the beginning.</p>}
          confirmLabel="Stop task"
          cancelLabel="Let it run"
          onConfirm={() => stop(open.task)}
          onCancel={() => setOpen(null)}
        />
      )}
      {/* Confirmation: maintenance that nobody misses until the disk is full. */}
      {open?.dialog === 'delete' && (
        <ConfirmDialog
          open
          title={`Delete task ${open.task.name}?`}
          message={
            <p>
              It will not run any more. To pause it, disable it instead.{' '}
              {!TASK_TYPES.find((type) => type.value === open.task.type)?.create &&
                TASK_TYPES.some((type) => type.value === open.task.type) &&
                'A task of this type cannot be created here again.'}
            </p>
          }
          confirmLabel="Delete task"
          cancelLabel="Keep task"
          onConfirm={() => remove(open.task)}
          onCancel={() => setOpen(null)}
        />
      )}
    </Page>
  );
}

function LastRun({ task }: { task: TaskXO }) {
  if (task.currentState !== 'WAITING') {
    return <Badge variant="info">{task.currentState === 'RUNNING' ? 'Running' : 'Stopping'}</Badge>;
  }
  if (!task.lastRunResult) return <span className="text-gray-600">Never</span>;
  const results: Record<string, { label: string; variant: 'success' | 'danger' | 'default' }> = {
    OK: { label: 'OK', variant: 'success' },
    ERROR: { label: 'Failed', variant: 'danger' },
    STOPPED: { label: 'Stopped', variant: 'default' },
  };
  const result = results[task.lastRunResult] ?? { label: task.lastRunResult, variant: 'default' as const };
  return (
    <>
      <span className="inline-flex items-center gap-2 whitespace-nowrap" title={formatDateTime(task.lastRun)}>
        <Badge variant={result.variant}>{result.label}</Badge>
        {formatRelative(task.lastRun)}
      </span>
      {task.message && <span className="mt-0.5 block text-xs text-gray-700">{task.message}</span>}
    </>
  );
}
