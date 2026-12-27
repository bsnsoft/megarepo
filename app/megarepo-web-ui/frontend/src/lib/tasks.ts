import type { TaskXO } from '../types/api';

/** What the task types are called, and what they are for. Those with `create` can be added by hand. */
export const TASK_TYPES: { value: string; label: string; description: string; create?: boolean }[] = [
  {
    value: 'repository.cleanup',
    label: 'Repository cleanup',
    description: 'Deletes what the cleanup policies select in the repositories they are applied to.',
    create: true,
  },
  {
    value: 'blobstore.compact',
    label: 'Blob store compaction',
    description: 'Deletes the files of artifacts that were deleted or replaced, after a grace period of 24 hours.',
    create: true,
  },
  {
    value: 'blobstore.check',
    label: 'Blob store check',
    description: 'Compares the files with the artifacts, in both directions, and reports what does not match.',
    create: true,
  },
  {
    value: 'docker.gc',
    label: 'Docker garbage collection',
    description: 'Deletes layers that no image uses any more.',
    create: true,
  },
  {
    value: 'proxy.negative-cache.purge',
    label: 'Purge proxy negative cache',
    description: 'Forgets which files an upstream did not have, so that they are asked for again.',
    create: true,
  },
  {
    value: 'audit.purge',
    label: 'Purge old audit log entries',
    description: 'Deletes entries of the audit log that are older than the retention time.',
    create: true,
  },
  {
    value: 'security.advisory.sync',
    label: 'Advisory sync',
    description: 'Fetches known vulnerabilities for the repository firewall.',
  },
  {
    value: 'security.nvd.sync',
    label: 'NVD sync',
    description: 'Fetches the vulnerability database for the NVD firewall.',
  },
  {
    value: 'security.firewall.facts.resolve',
    label: 'Component facts',
    description: 'Looks up age, license and origin of components for the rules of the firewall.',
  },
  {
    value: 'security.firewall.quarantine.reevaluate',
    label: 'Quarantine re-evaluation',
    description: 'Checks held components again after rules or known vulnerabilities have changed.',
  },
  {
    value: 'security.firewall.exemption.expiry',
    label: 'Firewall exemption expiry',
    description: 'Ends exemptions whose time has run out.',
  },
];

export function taskTypeLabel(type: string): string {
  return TASK_TYPES.find((candidate) => candidate.value === type)?.label ?? type;
}

export const SCHEDULES = [
  { cron: '', label: 'Only when started by hand' },
  { cron: '0 0 * * * ?', label: 'Every hour' },
  { cron: '0 0 3 * * ?', label: 'Every day at 03:00' },
  { cron: '0 0 3 ? * MON', label: 'Every Monday at 03:00' },
];

const DAYS: Record<string, string> = {
  MON: 'Monday', TUE: 'Tuesday', WED: 'Wednesday', THU: 'Thursday', FRI: 'Friday', SAT: 'Saturday', SUN: 'Sunday',
  1: 'Sunday', 2: 'Monday', 3: 'Tuesday', 4: 'Wednesday', 5: 'Thursday', 6: 'Friday', 7: 'Saturday',
};

/** The usual schedules in words. For all others the expression has to do, rather than a guess. */
export function describeSchedule(cron: string | null | undefined): string {
  if (!cron) return SCHEDULES[0].label;
  const [second, minute, hour, dayOfMonth, month, dayOfWeek, ...rest] = cron.trim().split(/\s+/);
  const isNumber = (value: string | undefined) => /^\d{1,2}$/.test(value ?? '');
  const always = (value: string | undefined) => value === '*' || value === '?';
  const step = /^(?:\*|\d{1,2})\/(\d{1,2})$/.exec(minute ?? '');
  if (second === '0' && step && [hour, dayOfMonth, month, dayOfWeek].every(always) && 60 % Number(step[1]) === 0) {
    return `Every ${step[1]} minutes`;
  }
  if (second !== '0' || !isNumber(minute) || rest.length > 0 || !always(month) || !always(dayOfMonth)) return cron;
  if (always(hour) && always(dayOfWeek)) return minute === '0' ? 'Every hour' : `Every hour at minute ${minute}`;
  if (!isNumber(hour)) return cron;
  const time = `${hour.padStart(2, '0')}:${minute.padStart(2, '0')}`;
  if (always(dayOfWeek)) return `Every day at ${time}`;
  const day = DAYS[dayOfWeek?.toUpperCase()];
  return day ? `Every ${day} at ${time}` : cron;
}

export function hasFailed(task: TaskXO): boolean {
  return task.lastRunResult === 'ERROR' && task.currentState === 'WAITING';
}
