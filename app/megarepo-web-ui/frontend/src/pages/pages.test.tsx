import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import App from '../App';
import { api } from '../api/client';
import { forgetMissingContentResult } from '../lib/missingContent';
import { asset, component, group, repository, task } from '../test/fixtures';
import { addHandler, mockFetch, type MockFetch, type RouteHandler } from '../test/harness';
import { adminToken, viewerToken } from '../test/token';

/**
 * The ways through the application that are used every day. The whole app is mounted, because
 * most of what used to be wrong was wrong between two pages: a search that did not react to the
 * field at the top, a filter lost on the way back, a form that ended nowhere.
 */

const REPOSITORIES = [
  repository('maven-releases', 'maven2', 'hosted'),
  repository('maven-central', 'maven2', 'proxy', { proxy: { remoteUrl: 'https://repo1.maven.org/maven2/' } }),
  group('maven-public', 'maven2', ['maven-releases', 'maven-central']),
  repository('npm-hosted', 'npm', 'hosted'),
  repository('files', 'raw', 'hosted'),
];

const STORE = {
  name: 'default',
  type: 'file',
  blobCount: 1,
  totalSizeInBytes: 1,
  availableSpaceInBytes: 700,
  capacityInBytes: 1000,
  repositories: ['maven-releases'],
  config: {},
};

const HEALTHY: RouteHandler[] = [
  { match: '/actuator/health', body: { status: 'UP', components: {} } },
  { match: '/security/users', body: [] },
  { match: '/security/users/me', body: { userId: 'somebody', status: 'ACTIVE', roles: [] } },
  { match: '/system/license', body: { licensed: false, activeUsers: 1, requiresPurchase: false, message: '' } },
  { match: '/status/check', body: { status: 'UP', version: '1.0.0', edition: 'MegaRepo' } },
  { match: '/security/repository-permissions', body: { enforced: true, updatedAt: '', updatedBy: 'admin' } },
  { match: '/admin/upstreams', body: [] },
  { match: '/admin/missing-blobs', body: { items: [], checked: 4, continuationToken: null } },
  { match: '/admin/empty-components', body: { count: 0, examples: [] } },
  { match: '/admin/firewall/quarantine/summary', body: { quarantined: 0, released: 0, blocked: 0 } },
  { match: '/firewall/exemptions/summary', body: { requested: 0 } },
  { match: '/blobstores', body: [{ ...STORE, capacityInBytes: 1e12, availableSpaceInBytes: 5e11 }] },
  { match: '/admin/blob-store-checks', body: [] },
  { match: '/tasks', body: [] },
  { match: '/cleanup-policies', body: [] },
  { match: '/repositories', body: REPOSITORIES },
  ...REPOSITORIES.map((item) => ({ match: `/repositories/${item.name}`, body: item })),
];

function open(path: string, handlers: RouteHandler[] = [], token = adminToken()): MockFetch {
  window.history.pushState({}, '', path);
  api.setToken(token);
  const mock = mockFetch([
    { match: '/security/auth/refresh', method: 'POST', body: { token } },
    ...HEALTHY,
    ...handlers,
  ]);
  render(<App />);
  return mock;
}

const urls = (mock: MockFetch) => mock.calls.map((call) => call.url);
const last = (mock: MockFetch, method: string) => mock.calls.filter((call) => call.method === method).pop();

beforeEach(() => {
  localStorage.clear();
  forgetMissingContentResult();
});

afterEach(() => {
  vi.unstubAllGlobals();
  api.setToken(null);
  localStorage.clear();
  window.history.pushState({}, '', '/');
});

describe('finding a component', () => {
  const found = (names: string[], token: string | null = null, total = names.length) => ({
    items: names.map((name) => component('maven2', `com.acme|${name}|1.0`, [asset(`${name}.jar`)])),
    continuationToken: token,
    total,
  });

  it('follows the search field at the top, also on the search page itself', async () => {
    const user = userEvent.setup();
    open('/search?q=first', [
      { match: 'q=first', body: found(['first-lib']) },
      { match: 'q=second', body: found(['second-lib']) },
    ]);
    expect(await screen.findByRole('link', { name: 'com.acme:first-lib' })).toBeInTheDocument();

    await user.type(screen.getByRole('searchbox', { name: 'Search all repositories' }), 'second{Enter}');

    expect(await screen.findByRole('link', { name: 'com.acme:second-lib' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'com.acme:first-lib' })).not.toBeInTheDocument();
    expect(screen.getByRole('searchbox', { name: 'Search components' })).toHaveValue('second');
  });

  it('says how many there are, and gets the rest', async () => {
    const user = userEvent.setup();
    open('/search?q=lib', [
      { match: '/search?q=lib', body: found(['a', 'b'], 'page2', 3) },
      { match: 'continuationToken=page2', body: found(['c'], null, 3) },
    ]);
    expect(await screen.findByText('2 of 3 components')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Load more' }));
    expect(await screen.findByText('All 3 components')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'com.acme:a' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'com.acme:c' })).toBeInTheDocument();
  });

  it('keeps the filters in the address', async () => {
    const user = userEvent.setup();
    const mock = open('/search?q=lib', [{ match: '/search?', body: found(['a']) }]);
    await screen.findByRole('link', { name: 'com.acme:a' });
    await user.selectOptions(screen.getByLabelText('Repository'), 'maven-public');
    await waitFor(() => expect(urls(mock)).toContain('/api/v1/search?q=lib&repository=maven-public'));
    expect(window.location.search).toBe('?q=lib&repository=maven-public');
  });

  it('does not show an error as an empty result', async () => {
    open('/search?q=lib', [{ match: '/search?', status: 500, body: { message: 'Database is away' } }]);
    expect(await screen.findByText('Database is away')).toBeInTheDocument();
    expect(screen.queryByText('No component found')).not.toBeInTheDocument();
  });
});

describe('using a component', () => {
  it('gives the coordinates with the address of the group that has the rest as well', async () => {
    const lib = component('maven2', 'com.acme|lib|1.0', [asset('com/acme/lib/1.0/lib-1.0.jar')], {
      id: 'c1',
      repository: 'maven-releases',
    });
    open('/browse/maven-releases/components/c1', [{ match: '/components/c1', body: lib }], viewerToken());

    const source = await screen.findByLabelText('Get it from');
    expect(source).toHaveValue('maven-public');
    expect(screen.getByText(/<artifactId>lib<\/artifactId>/)).toBeInTheDocument();
    expect(screen.getByText(/repository\/maven-public\//)).toBeInTheDocument();
  });

  it('shows the parts of an image, and deletes the tag, not single layers', async () => {
    const user = userEvent.setup();
    const image = component('docker', 'team|app|1.0', [asset('v2/team/app/manifests/1.0'), asset('v2/team/app/blobs/sha256:c'), asset('v2/team/app/blobs/sha256:l')], {
      id: 'i1',
      repository: 'docker-hosted',
    });
    const mock = open('/browse/docker-hosted/components/i1', [
      { match: '/components/i1', body: image },
      { match: '/components/i1', method: 'DELETE', status: 204 },
      { match: '/docker/registry', body: { defaultRepository: 'docker-hosted' } },
      { match: '/search', body: { items: [], continuationToken: null, total: 0 } },
    ]);
    expect(await screen.findByText('Layer 1')).toBeInTheDocument();
    expect(await screen.findByText(/docker pull localhost(:\d+)?\/team\/app:1.0/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Delete (sha256|1\.0)/ })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Delete tag' }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete tag' }));
    await waitFor(() => expect(last(mock, 'DELETE')?.url).toBe('/api/v1/components/i1'));
    await waitFor(() => expect(window.location.pathname).toBe('/browse/docker-hosted'));
  });
});

describe('creating a repository', () => {
  it('leads to the new repository, and into the groups that were chosen', async () => {
    const user = userEvent.setup();
    const created = repository('team-releases', 'maven2', 'hosted', { storage: { writePolicy: 'ALLOW_ONCE' } });
    const mock = open('/admin/repositories/create?format=maven2&type=hosted', [
      { match: '/repositories', method: 'POST', status: 201, body: created },
      { match: '/repositories/maven-public/members', body: ['maven-releases', 'added-meanwhile'] },
      { match: '/repositories/maven-public/members', method: 'PUT', body: [] },
      { match: '/repositories/team-releases', body: created },
    ]);
    await user.type(await screen.findByLabelText('Repository Name'), 'team-releases');
    await user.click(await screen.findByLabelText('maven-public'));
    await user.click(screen.getByRole('button', { name: 'Create Repository' }));

    expect(await screen.findByRole('heading', { name: 'Publish to this repository' })).toBeInTheDocument();
    expect(window.location.pathname).toBe('/admin/repositories/team-releases');
    expect(last(mock, 'PUT')?.body).toEqual(['team-releases', 'maven-releases', 'added-meanwhile']);
  });

  it('says at the field what is wrong, and keeps what was entered', async () => {
    const user = userEvent.setup();
    const mock = open('/admin/repositories/create?format=npm&type=proxy');
    const name = await screen.findByLabelText('Repository Name');
    await waitFor(() => expect(urls(mock)).toContain('/api/v1/repositories'));
    await user.type(name, 'files');
    await user.clear(screen.getByLabelText('Remote URL'));
    await user.type(screen.getByLabelText('Remote URL'), 'registry.example.com');
    await user.click(screen.getByRole('button', { name: 'Create Repository' }));

    expect(name).toHaveAccessibleDescription(/already a repository with this name/);
    await waitFor(() => expect(name).toHaveFocus());
    expect(screen.getByLabelText('Remote URL')).toHaveAccessibleDescription(/starting with https/);
    expect(screen.getByLabelText('Remote URL')).toHaveValue('registry.example.com');
    expect(last(mock, 'POST')?.url).not.toBe('/api/v1/repositories');
  });

  it('can be done for Docker', async () => {
    open('/admin/repositories/create');
    expect(await screen.findByRole('button', { name: 'Docker (Hosted)' })).toBeInTheDocument();
  });
});

it('deleting a repository names what is lost and asks for its name', async () => {
  const user = userEvent.setup();
  const mock = open('/admin/repositories/maven-releases', [
    { match: '/repositories/maven-releases', method: 'DELETE', status: 204 },
  ]);
  await user.click(await screen.findByRole('button', { name: 'Delete repository' }));
  const dialog = screen.getByRole('dialog');
  expect(dialog).toHaveTextContent('2 components with 4 files (2.0 KB)');
  await waitFor(() => expect(dialog).toHaveTextContent('member of maven-public'));

  await user.click(within(dialog).getByRole('button', { name: 'Delete repository' }));
  expect(last(mock, 'DELETE')).toBeUndefined();
  await user.type(within(dialog).getByRole('textbox'), 'maven-releases');
  await user.click(within(dialog).getByRole('button', { name: 'Delete repository' }));
  await waitFor(() => expect(last(mock, 'DELETE')?.url).toBe('/api/v1/repositories/maven-releases'));
  await waitFor(() => expect(window.location.pathname).toBe('/admin/repositories'));
});

describe('the dashboard', () => {
  it('tells an administrator what to do, the worst first', async () => {
    open('/', [
      {
        match: '/security/users',
        body: [
          { userId: 'admin', status: 'CHANGE_PASSWORD', roles: ['nx-admin'] },
          { userId: 'jane', status: 'CHANGE_PASSWORD', roles: ['nx-viewer'] },
        ],
      },
      { match: '/security/users/me', body: { userId: 'boss', status: 'ACTIVE', roles: ['nx-admin'] } },
      {
        match: '/admin/upstreams',
        body: [
          { repository: 'maven-central', online: true, state: 'FAILING', problem: 'answers with an error (HTTP 503)', lastFailure: new Date().toISOString() },
          { repository: 'switched-off', online: false, state: 'FAILING', problem: 'x', lastFailure: null },
          { repository: 'unused', online: true, state: 'UNKNOWN' },
        ],
      },
      { match: '/blobstores', body: [{ ...STORE, capacityInBytes: 1e12, availableSpaceInBytes: 7e10 }] },
      { match: '/tasks', body: [task({ lastRunResult: 'ERROR', message: 'disk full' }), task({ id: 't2', name: 'Fine', lastRunResult: 'OK' })] },
      { match: '/admin/missing-blobs', body: { items: [{ assetId: 'a', path: 'x', missingParts: [] }], checked: 9, continuationToken: null } },
      { match: '/admin/firewall/quarantine/summary', body: { quarantined: 5, released: 0, blocked: 0 } },
      { match: '/firewall/exemptions/summary', body: { requested: 1 } },
    ]);

    expect(await screen.findByText('Needs attention (6)')).toBeInTheDocument();
    const texts = screen.getAllByRole('listitem').map((item) => item.textContent);
    expect(texts[0]).toContain('Administrator admin still has the initial password');
    expect(texts[1]).toContain('The upstream of maven-central answers with an error (HTTP 503)');
    expect(texts[2]).toContain('Task "Nightly" has faileddisk full');
    expect(texts[3]).toContain('A disk is 93 % full');
    expect(texts[4]).toContain('5 components held by the firewall');
    expect(texts[5]).toContain('1 request for a firewall exemption');
    expect(await screen.findByText('The content of 1 file is missing')).toBeInTheDocument();
    expect(screen.queryByText(/switched-off|jane/)).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Show files' })).toHaveAttribute('href', '/admin/missing-content');
  });

  it('points out what makes builds get the wrong or everybody the right to everything', async () => {
    open('/', [
      { match: '/security/repository-permissions', body: { enforced: false, updatedAt: '', updatedBy: null } },
      {
        match: '/repositories',
        body: [
          repository('own', 'npm', 'hosted'),
          repository('public', 'npm', 'proxy'),
          group('wrong', 'npm', ['public', 'own']),
          group('right', 'npm', ['own', 'public']),
        ],
      },
    ]);
    expect(await screen.findByText('Needs attention (2)')).toBeInTheDocument();
    expect(screen.getByText('Repository permissions are not enforced')).toBeInTheDocument();
    expect(screen.getByText('The group wrong asks a proxy before your own repositories')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Change the order' })).toHaveAttribute('href', '/admin/repositories/wrong/edit');
  });

  it('does not take a failed check for good news', async () => {
    open('/', [{ match: '/admin/upstreams', status: 500, body: { message: 'Timeout' } }]);
    expect(await screen.findByText('The upstreams could not be checked')).toBeInTheDocument();
    expect(screen.getByText(/^Nothing to do: server, accounts, permissions, groups, disks, stored files, tasks, firewall and license\.$/)).toBeInTheDocument();
  });

  it('deletes components without files, after a question', async () => {
    const examples = [
      { repository: 'maven-releases', format: 'maven2', namespace: 'com.acme', name: 'lib', version: '1.0', createdAt: '' },
    ];
    const mock = open('/admin/missing-content', [
      {
        match: '/admin/empty-components',
        method: 'GET',
        responses: [{ body: { count: 230, examples } }, { body: { count: 0, examples: [] } }],
      },
      { match: '/admin/empty-components', method: 'DELETE', body: { deleted: 230 } },
    ]);
    expect(await screen.findByText('230 components without files')).toBeInTheDocument();
    expect(screen.getByText('com.acme:lib:1.0')).toBeInTheDocument();
    expect(screen.getByText('and 229 more')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Delete 230 components' }));
    const dialog = await screen.findByRole('dialog');
    expect(mock.calls.some((call) => call.method === 'DELETE')).toBe(false);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Delete 230 components' }));

    await waitFor(() => expect(screen.queryByText('230 components without files')).not.toBeInTheDocument());
    expect(screen.getByText('230 components without files deleted')).toBeInTheDocument();
    expect(mock.calls.some((call) => call.method === 'DELETE' && call.url.endsWith('/admin/empty-components'))).toBe(true);
  });

  it('leaves the search for missing files on S3 to a click', async () => {
    const mock = open('/', [{ match: '/blobstores', body: [{ ...STORE, type: 's3', capacityInBytes: null, availableSpaceInBytes: null }] }]);
    const button = await screen.findByRole('button', { name: 'Check stored files' });
    expect(urls(mock).some((url) => url.includes('missing-blobs'))).toBe(false);
    await userEvent.click(button);
    expect(await screen.findByText(/No content is missing: 4 files checked/)).toBeInTheDocument();
  });

  it('asks nothing an ordinary account may not know, and helps with the tools', async () => {
    const mock = open('/', [], viewerToken());
    expect(await screen.findByLabelText('Repository')).toHaveValue('maven-public');
    expect(screen.getByText(/repository\/maven-public\//)).toBeInTheDocument();
    expect(screen.queryByText(/Needs attention/)).not.toBeInTheDocument();
    expect(urls(mock).filter((url) => /admin|tasks|blobstores|\/security\/users$/.test(url))).toEqual([]);
  });
});

describe('tasks', () => {
  it('shows why one has failed, without having to point at anything', async () => {
    open('/admin/tasks', [{ match: '/tasks', body: [task({ lastRunResult: 'ERROR', message: 'No space left', lastRun: '2026-08-01T01:00:00Z' })] }]);
    expect(await screen.findByRole('alert')).toHaveTextContent(/Nightly.*No space left/);
  });

  it('keeps the dialog open with the reason if a schedule is refused', async () => {
    const user = userEvent.setup();
    const mock = open('/admin/tasks', [
      { match: '/tasks', body: [task()] },
      { match: '/tasks/t1', method: 'PUT', status: 400, body: { message: 'Not a schedule: every day' } },
    ]);
    await user.click(await screen.findByRole('button', { name: 'Edit Nightly' }));
    await user.selectOptions(screen.getByLabelText('Schedule'), 'Cron expression');
    await user.clear(screen.getByLabelText('Cron expression'));
    await user.type(screen.getByLabelText('Cron expression'), 'every day');
    await user.click(screen.getByRole('button', { name: 'Save Task' }));
    expect(await screen.findByText('Not a schedule: every day')).toBeInTheDocument();
    expect(screen.getByLabelText('Cron expression')).toHaveValue('every day');
    expect(last(mock, 'PUT')?.body).toEqual({ name: 'Nightly', type: 'repository.cleanup', cronExpression: 'every day', enabled: true });
  });
});

describe('the audit log', () => {
  const entry = (id: number, path: string) => ({ id, timestamp: '2026-08-01T09:00:00Z', userId: 'jane', action: 'DELETE', repository: 'files', path, ipAddress: '10.0.0.1' });

  it('lets the server filter, with all conditions at once', async () => {
    const user = userEvent.setup();
    const mock = open('/admin/audit?action=DELETE', [{ match: '/audit', body: { items: [entry(1, 'a.txt')], continuationToken: null, total: 1 } }]);
    await screen.findByText('a.txt');
    await user.type(screen.getByLabelText('User'), 'jane');
    await waitFor(() => expect(urls(mock)).toContain('/api/v1/audit?user=jane&action=DELETE'));
    await user.click(screen.getByRole('button', { name: 'Clear filters' }));
    await waitFor(() => expect(urls(mock).pop()).toBe('/api/v1/audit'));
    expect(screen.getByLabelText('User')).toHaveValue('');
  });

  it('goes back further than the first page', async () => {
    const user = userEvent.setup();
    open('/admin/audit', [
      { match: '/audit', body: { items: [entry(1, 'new.txt')], continuationToken: 'older', total: 2 } },
      { match: 'continuationToken=older', body: { items: [entry(2, 'old.txt')], continuationToken: null, total: 2 } },
    ]);
    await user.click(await screen.findByRole('button', { name: 'Load more' }));
    expect(await screen.findByText('old.txt')).toBeInTheDocument();
  });
});

describe('blob stores', () => {
  const report = {
    blobs: 50, bytes: 5000, orphanedBlobs: 0, orphanedBytes: 0, orphanedExamples: [], orphanedBlobsRemoved: false,
    removalPreventedBy: null, assetsWithoutContent: 0, foreignFiles: 0, foreignBytes: 0,
  };
  const check = (more: object, waiting = { blobs: 0, bytes: 0 }) => ({
    match: '/admin/blob-store-checks',
    body: [{ blobStore: 'default', checkedAt: '2026-12-27T05:00:00Z', report: { ...report, ...more }, waiting }],
  });

  it('say what is still to be deleted, and what the last check has found', async () => {
    open('/admin/blobstores', [
      check({ orphanedBlobs: 3, orphanedBytes: 2048, assetsWithoutContent: 1 }, { blobs: 12, bytes: 1048576 }),
    ]);
    expect(await screen.findByText(/in 12 files of deleted and replaced artifacts will be free soon/)).toBeInTheDocument();
    expect(screen.getByRole('cell', { name: '1.0 MB' })).toBeInTheDocument();
    expect(screen.getByText(/3 files \(2.0 KB\) that no artifact uses/)).toBeInTheDocument();
    expect(screen.getByText(/the file of 1 artifact is missing/)).toBeInTheDocument();
    expect(screen.queryByText(/Every file belongs/)).not.toBeInTheDocument();
  });

  it('say so when nothing is wrong, and when nobody has looked yet', async () => {
    open('/admin/blobstores', [check({})]);
    expect(await screen.findByText(/Every file belongs to an artifact/)).toBeInTheDocument();
    cleanup();
    open('/admin/blobstores', [
      { match: '/admin/blob-store-checks', body: [{ blobStore: 'default', checkedAt: null, report: null, waiting: { blobs: 0, bytes: 0 } }] },
    ]);
    expect(await screen.findByText(/Not compared yet/)).toBeInTheDocument();
  });

  it('are pointed out on the dashboard if earlier versions have left files behind', async () => {
    open('/', [check({ orphanedBlobs: 3, orphanedBytes: 2048 })]);
    expect(await screen.findByText('2.0 KB on the disk belong to no artifact')).toBeInTheDocument();
  });
});

describe('cleanup policies', () => {
  it('say when they do nothing', async () => {
    open('/admin/cleanup', [
      {
        match: '/cleanup-policies',
        body: [
          { name: 'idle', format: null, notes: null, criteria: { lastBlobUpdated: 30 }, repositories: [], unknownCriteria: [] },
          { name: 'foreign', format: null, notes: null, criteria: { age: 1 }, repositories: ['files'], unknownCriteria: ['age'] },
        ],
      },
    ]);
    expect(await screen.findByText('1 policy without a repository')).toBeInTheDocument();
    expect(screen.getByText('Files that have not been updated for 30 days')).toBeInTheDocument();
    expect(screen.getByText('Nothing, because of unknown criteria: age')).toBeInTheDocument();
  });

  it('show what they would delete before they are saved, and forget it when they change', async () => {
    const user = userEvent.setup();
    const mock = open('/admin/cleanup', [
      {
        match: '/cleanup-policies/preview',
        method: 'POST',
        body: { assetsToDelete: [asset('old/lib-SNAPSHOT.jar')], totalSize: 4096, count: 1200 },
      },
    ]);
    await user.click(await screen.findByRole('button', { name: 'Create Policy' }));
    const dialog = within(screen.getByRole('dialog'));
    await user.type(dialog.getByLabelText(/^Path/), 'old/.*');
    expect(dialog.queryByRole('button', { name: /would delete now/ })).not.toBeInTheDocument();
    await user.click(dialog.getByRole('checkbox', { name: 'maven-releases (hosted)' }));
    await user.click(dialog.getByRole('button', { name: 'Show what it would delete now' }));

    expect(await dialog.findByText(/1,200 files, 4.0 KB$/)).toBeInTheDocument();
    expect(dialog.getByText('old/lib-SNAPSHOT.jar')).toBeInTheDocument();
    expect(last(mock, 'POST')).toMatchObject({
      url: '/api/v1/cleanup-policies/preview?repository=maven-releases',
      body: { criteria: { regex: 'old/.*' } },
    });

    await user.type(dialog.getByLabelText('Not updated for'), '30');
    expect(dialog.queryByText('old/lib-SNAPSHOT.jar')).not.toBeInTheDocument();
  });

  it('are applied to the repositories that were chosen', async () => {
    const user = userEvent.setup();
    const mock = open('/admin/cleanup', [{ match: '/cleanup-policies', method: 'POST', status: 201, body: {} }]);
    await user.click(await screen.findByRole('button', { name: 'Create Policy' }));
    const dialog = screen.getByRole('dialog');
    await user.type(within(dialog).getByLabelText('Policy Name'), 'old');
    await user.click(within(dialog).getByRole('button', { name: 'Old pre-releases' }));
    expect(dialog).toHaveTextContent('Will be deleted: Files of pre-releases that have not been updated for 7 days.');
    await user.click(within(dialog).getByLabelText('files (hosted)'));
    // A group stores nothing, so there is nothing to clean up in it.
    expect(within(dialog).queryByLabelText(/maven-public/)).not.toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Create Policy' }));
    await waitFor(() =>
      expect(last(mock, 'POST')?.body).toEqual({
        name: 'old',
        format: null,
        notes: null,
        criteria: { releaseType: 'PRERELEASES', lastBlobUpdated: 7 },
        repositories: ['files'],
      }),
    );
  });
});

describe('settings that are easily lost', () => {
  it('an LDAP server can be changed', async () => {
    const user = userEvent.setup();
    const server = { name: 'corp', sortOrder: 3, protocol: 'ldap', hostname: 'old.example.com', port: 389, searchBase: 'dc=x', enabled: true, authPassword: null, connectionTimeout: 30, retryDelay: 0, maxRetries: 3 };
    const mock = open('/admin/ldap', [
      { match: '/security/ldap', body: [server] },
      { match: '/security/ldap/corp', method: 'PUT', body: server },
    ]);
    await user.click(await screen.findByRole('button', { name: 'Edit corp' }));
    await user.selectOptions(screen.getByLabelText('Protocol'), 'ldaps');
    await user.click(screen.getByRole('button', { name: 'Save Server' }));
    // The port goes along, and the empty password means that the stored one is kept.
    await waitFor(() => expect(last(mock, 'PUT')?.body).toMatchObject({ protocol: 'ldaps', port: 636, sortOrder: 3, authPassword: null }));
  });

  it('an LDAP server can be filled in for Active Directory', async () => {
    const user = userEvent.setup();
    const mock = open('/admin/ldap', [
      { match: '/security/ldap', body: [] },
      { match: '/security/ldap', method: 'POST', status: 201, body: {} },
    ]);
    await user.click(await screen.findByRole('button', { name: 'Add Server' }));
    await user.type(screen.getByLabelText('Name'), 'corp');
    await user.click(screen.getByRole('button', { name: 'Fill in for Active Directory' }));
    await user.type(screen.getByLabelText('Hostname'), 'dc1.corp.example.com');
    await user.type(screen.getByLabelText('Search Base'), 'DC=corp,DC=example,DC=com');
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Add Server' }));
    await waitFor(() =>
      expect(last(mock, 'POST')?.body).toMatchObject({
        name: 'corp', protocol: 'ldaps', port: 636, userBaseDn: '', userObjectClass: 'user',
        userIdAttribute: 'sAMAccountName', groupType: 'dynamic', userMemberOfAttribute: 'memberOf',
      }),
    );
  });

  it('the check of an LDAP server says what is wrong, until somebody has read it', async () => {
    const user = userEvent.setup();
    open('/admin/ldap', [
      { match: '/security/ldap', body: [{ name: 'corp', protocol: 'ldap', hostname: 'x', port: 389, searchBase: 'dc=x', enabled: true }] },
      { match: '/security/ldap/corp/verify', method: 'POST', body: { server: 'corp', success: false, message: 'Cannot connect or log in: x:389' } },
    ]);
    await user.click(await screen.findByRole('button', { name: 'Verify corp' }));
    expect(await screen.findByText('Cannot connect or log in: x:389.')).toBeInTheDocument();
  });

  /** The page asked for the certificates of a host, without naming one, and showed the error as "none". */
  it('the certificates are those of the trust store', async () => {
    const mock = open('/admin/ssl', [
      { match: '/security/ssl/truststore', body: [{ id: 'c1', subjectCommonName: 'My CA', issuerCommonName: 'My CA', fingerprint: 'AB:CD', expiresOn: '2099-01-01' }] },
    ]);
    expect(await screen.findByText('AB:CD')).toBeInTheDocument();
    expect(urls(mock)).toContain('/api/v1/security/ssl/truststore');
  });
});

describe('getting back', () => {
  it('to the page one was sent away from', async () => {
    const user = userEvent.setup();
    window.history.pushState({}, '', '/login?from=%2Fsearch%3Fq%3Dlib');
    mockFetch([...HEALTHY, { match: '/search?q=lib', body: { items: [], continuationToken: null, total: 0 } }, { match: '/security/auth/login', method: 'POST', body: { token: adminToken() } }]);
    render(<App />);
    await user.type(screen.getByLabelText('Username'), 'jane');
    await user.type(screen.getByLabelText('Password'), 'secret{Enter}');
    expect(await screen.findByRole('heading', { name: 'Search' })).toBeInTheDocument();
    expect(window.location.search).toBe('?q=lib');
  });

  it.each(['https://evil.example.com', '//evil.example.com', '/\\evil.example.com', 'javascript:alert(1)'])(
    'but not to another site: %s',
    async (target) => {
      const user = userEvent.setup();
      window.history.pushState({}, '', `/login?from=${encodeURIComponent(target)}`);
      mockFetch([...HEALTHY, { match: '/security/auth/login', method: 'POST', body: { token: viewerToken() } }]);
      render(<App />);
      await user.type(screen.getByLabelText('Username'), 'jane');
      await user.type(screen.getByLabelText('Password'), 'secret{Enter}');
      expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
      expect(window.location.pathname).toBe('/');
    },
  );

  it('from an address that does not exist', async () => {
    open('/admin/nothing-here');
    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
    expect(document.title).toBe('Page not found · MegaRepo');
  });
});

describe('the frame of the application', () => {
  it('has the name of the page in the title of the tab', async () => {
    addHandler(open('/admin/tasks'), { match: '/unused' });
    await waitFor(() => expect(document.title).toBe('Tasks · MegaRepo'));
  });

  it('says so when the database is away, although the server answers', async () => {
    open('/browse', [{ match: '/actuator/health', status: 503, body: { status: 'DOWN', components: { db: { status: 'DOWN' } } } }]);
    expect(await screen.findByRole('link', { name: 'System problem' })).toHaveAttribute('href', '/admin/status');
  });

  it('shows what the server consists of to administrators, who are the only ones to be told', async () => {
    const details = { match: '/actuator/health', body: { status: 'UP', components: { db: { status: 'UP' } } } };
    open('/admin/status', [details]);
    expect(await screen.findByRole('rowheader', { name: 'Database' })).toBeInTheDocument();
    cleanup();
    open('/admin/status', [{ match: '/actuator/health', body: { status: 'UP' } }], viewerToken());
    expect(await screen.findByRole('heading', { name: 'Server' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Components' })).not.toBeInTheDocument();
    expect(screen.queryByText(/details are not available/)).not.toBeInTheDocument();
  });

  it('jumps to the search with a slash, but not while somebody is typing', async () => {
    const user = userEvent.setup();
    open('/browse');
    const filter = await screen.findByRole('searchbox', { name: 'Filter by name or format' });
    await user.keyboard('/');
    const search = screen.getByRole('searchbox', { name: 'Search all repositories' });
    expect(search).toHaveFocus();
    expect(search).toHaveValue('');
    await user.type(filter, 'a/b');
    expect(filter).toHaveValue('a/b');
  });
});
