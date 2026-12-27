import { api } from '../api/client';
import { exemptionApi, quarantineApi } from '../api/firewall';
import { ADMIN_ROLE } from '../auth/AuthContext';
import type {
  ApiUser,
  BlobStore,
  BlobStoreCheck,
  LicenseStatus,
  Repository,
  RepositoryPermissionSettings,
  TaskXO,
  Upstream,
} from '../types/api';
import { disksOf, levelOf } from './disks';
import { formatBytes, formatCount, formatRelative } from './format';
import { kindOf, membersOf, proxyBeforeHosted } from './formats';
import { fetchHealth } from './health';
import { hasFailed } from './tasks';

export type Severity = 'danger' | 'warning' | 'info';

/** Something an administrator has to do something about, and where. */
export interface Problem {
  id: string;
  severity: Severity;
  title: string;
  detail?: string;
  action: { label: string; to: string };
}

export interface Check {
  id: string;
  /** What is checked, as in "Nothing to do: upstreams, disks and tasks are fine." */
  subject: string;
  run: () => Promise<Problem[]>;
}

const HEALTH_NAMES: Record<string, string> = { db: 'The database', blobStore: 'The blob store', diskSpace: 'The disk' };

/** Each one stands for itself: if one cannot be made, the others are shown all the same. */
export const CHECKS: Check[] = [
  {
    id: 'health',
    subject: 'server',
    run: async () => {
      const health = await fetchHealth();
      if (!health || health.status === 'UP') return [];
      const down = Object.entries(health.components ?? {}).filter(([, component]) => component.status !== 'UP');
      return [
        {
          id: 'health',
          severity: 'danger',
          title: 'The server reports a problem',
          detail: down.map(([name, component]) => `${HEALTH_NAMES[name] ?? name}: ${component.status}`).join(', '),
          action: { label: 'Show status', to: '/admin/status' },
        },
      ];
    },
  },
  {
    id: 'accounts',
    subject: 'accounts',
    run: async () =>
      (await api.get<ApiUser[]>('/security/users'))
        .filter((user) => user.status === 'CHANGE_PASSWORD' && user.roles.includes(ADMIN_ROLE))
        .map((user) => ({
          id: `account-${user.userId}`,
          severity: 'danger',
          title: `Administrator ${user.userId} still has the initial password`,
          detail: 'Whoever knows it can take over the account. The next login with it has to choose a new one.',
          action: { label: 'Show users', to: '/admin/users' },
        })),
  },
  {
    id: 'permissions',
    subject: 'permissions',
    run: async () =>
      (await api.get<RepositoryPermissionSettings>('/security/repository-permissions')).enforced === false
        ? [
            {
              id: 'permissions',
              severity: 'warning',
              title: 'Repository permissions are not enforced',
              detail: 'Every account can read, publish and delete in every repository, whatever its roles say.',
              action: { label: 'See who would lose access', to: '/admin/repository-permissions' },
            },
          ]
        : [],
  },
  {
    id: 'upstreams',
    subject: 'upstreams',
    run: async () =>
      (await api.get<Upstream[]>('/admin/upstreams'))
        .filter((upstream) => upstream.state === 'FAILING' && upstream.online)
        .map((upstream) => ({
          id: `upstream-${upstream.repository}`,
          severity: 'danger',
          title: `The upstream of ${upstream.repository} ${upstream.problem ?? 'does not work'}`,
          detail: `Last asked ${formatRelative(upstream.lastFailure)}. Only what is in the cache is delivered.`,
          action: { label: 'Show repository', to: `/admin/repositories/${upstream.repository}` },
        })),
  },
  {
    id: 'groups',
    subject: 'groups',
    run: async () => {
      const repositories = await api.get<Repository[]>('/repositories');
      const groups = repositories.filter(
        (repository) => kindOf(repository) === 'group' && proxyBeforeHosted(membersOf(repository), repositories),
      );
      if (groups.length === 0) return [];
      const single = groups.length === 1;
      return [
        {
          id: 'groups',
          severity: 'warning',
          title: single
            ? `The group ${groups[0].name} asks a proxy before your own repositories`
            : `${groups.length} groups ask a proxy before your own repositories`,
          detail: `${single ? '' : `${groups.map((group) => group.name).join(', ')}. `}Clients get the public package if it has the same name as an internal one.`,
          action: single
            ? { label: 'Change the order', to: `/admin/repositories/${groups[0].name}/edit` }
            : { label: 'Show groups', to: '/admin/repositories?type=group' },
        },
      ];
    },
  },
  {
    id: 'disks',
    subject: 'disks',
    run: async () =>
      disksOf(await api.get<BlobStore[]>('/blobstores'))
        .filter((disk) => levelOf(disk) !== 'ok')
        .map((disk) => ({
          id: `disk-${disk.stores[0]}`,
          severity: levelOf(disk) === 'critical' ? 'danger' : 'warning',
          title: `A disk is ${disk.usedPercent} % full, ${formatBytes(disk.available)} are left`,
          detail: `Used by ${disk.stores.length > 3 ? `${disk.stores.slice(0, 2).join(', ')} and ${disk.stores.length - 2} more blob stores` : disk.stores.join(', ')}. Without free space, uploads and proxies fail.`,
          action: { label: 'Show blob stores', to: '/admin/blobstores' },
        })),
  },
  {
    id: 'files',
    subject: 'stored files',
    run: async () => {
      const orphaned = (await api.get<BlobStoreCheck[]>('/admin/blob-store-checks'))
        .map((check) => check.report)
        .filter((report) => report && report.orphanedBlobs > 0 && !report.orphanedBlobsRemoved);
      if (orphaned.length === 0) return [];
      const files = orphaned.reduce((sum, report) => sum + (report?.orphanedBlobs ?? 0), 0);
      const bytes = orphaned.reduce((sum, report) => sum + (report?.orphanedBytes ?? 0), 0);
      return [
        {
          id: 'files',
          severity: 'info',
          title: `${formatBytes(bytes)} on the disk belong to no artifact`,
          detail: `${formatCount(files, 'file')} that earlier versions left behind. They stay until you allow MegaRepo to delete them.`,
          action: { label: 'Show blob stores', to: '/admin/blobstores' },
        },
      ];
    },
  },
  {
    id: 'tasks',
    subject: 'tasks',
    run: async () =>
      (await api.get<TaskXO[]>('/tasks')).filter(hasFailed).map((task) => ({
        id: `task-${task.id}`,
        severity: 'danger',
        title: `Task "${task.name}" has failed`,
        detail: `${task.message || 'No reason given'} (${formatRelative(task.lastRun)})`,
        action: { label: 'Show tasks', to: '/admin/tasks' },
      })),
  },
  {
    id: 'firewall',
    subject: 'firewall',
    run: async () => {
      const [quarantine, exemptions] = await Promise.all([quarantineApi.summary(), exemptionApi.summary()]);
      const problems: Problem[] = [];
      if (quarantine && quarantine.quarantined > 0) {
        problems.push({
          id: 'quarantine',
          severity: 'warning',
          title: `${formatCount(quarantine.quarantined, 'component')} held by the firewall`,
          detail: 'Each of them waits for somebody to release it or to block it for good.',
          action: { label: 'Decide', to: '/admin/firewall/quarantine' },
        });
      }
      if (exemptions.requested > 0) {
        problems.push({
          id: 'exemptions',
          severity: 'warning',
          title: `${formatCount(exemptions.requested, 'request')} for a firewall exemption`,
          detail: 'Somebody is waiting for an answer.',
          action: { label: 'Decide', to: '/admin/firewall/exemptions?state=REQUESTED' },
        });
      }
      return problems;
    },
  },
  {
    id: 'license',
    subject: 'license',
    run: async () => {
      const license = await api.get<LicenseStatus>('/system/license');
      return license.requiresPurchase
        ? [
            {
              id: 'license',
              severity: 'info',
              title: 'This installation needs a license',
              detail: license.message,
              action: { label: 'Show license', to: '/admin/license' },
            },
          ]
        : [];
    },
  },
];
