import { afterEach, describe, expect, it } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import App from '../../../App';
import { api } from '../../../api/client';
import { mockFetch, type MockFetch, type RouteHandler } from '../../../test/harness';
import { adminToken, viewerToken } from '../../../test/token';
import type { Component, Repository, RepositoryPermissionLoss, RepositoryPermissions } from '../../../types/api';

const NOTHING: RepositoryPermissions = {
  upload: false,
  deleteArtifacts: false,
  changeSettings: false,
  deleteRepository: false,
};

function repository(name: string, permissions: Partial<RepositoryPermissions> = {}, format = 'raw'): Repository {
  return {
    name,
    format,
    type: 'hosted',
    url: `/repository/${name}`,
    online: true,
    attributes: {},
    componentCount: 1,
    assetCount: 1,
    totalSize: 1,
    permissions: { ...NOTHING, ...permissions },
  };
}

function loss(overrides: Partial<RepositoryPermissionLoss>): RepositoryPermissionLoss {
  return {
    userId: 'old-ci',
    guest: false,
    repository: 'releases',
    format: 'maven2',
    permission: 'add',
    requests: 12,
    lastAt: '2026-12-20T10:00:00Z',
    certain: true,
    ...overrides,
  };
}

function mount(path: string, token: string, handlers: RouteHandler[]): MockFetch {
  window.history.pushState({}, '', path);
  api.setToken(token);
  const mock = mockFetch([
    { match: '/security/auth/refresh', method: 'POST', body: { token } },
    { match: '/status/check', body: { status: 'UP', version: '1.0.0', edition: 'MegaRepo' } },
    { match: '/system/license', body: { licensed: false, activeUsers: 1, message: '' } },
    { match: '/security/users/me', body: { userId: 'x', status: 'ACTIVE', roles: [] } },
    { match: '/repositories', body: [] },
    { match: '/security/roles', body: [] },
    ...handlers,
  ]);
  render(<App />);
  return mock;
}

const OFF: RouteHandler = {
  match: /repository-permissions$/,
  method: 'GET',
  body: { enforced: false, updatedAt: '2026-12-01T10:00:00Z', updatedBy: null },
};

afterEach(() => {
  api.setToken(null);
  window.history.pushState({}, '', '/');
});

describe('the switch', () => {
  it('names who would lose access, and asks before it takes it away', async () => {
    const mock = mount('/admin/repository-permissions', adminToken(), [
      OFF,
      {
        match: '/preview',
        body: {
          since: '2026-11-27T10:00:00Z',
          coveredSince: null,
          losses: [
            loss({}),
            loss({ permission: 'delete', requests: 1 }),
            loss({ userId: 'new-ci', permission: 'edit', certain: false }),
            loss({ userId: 'anonymous', guest: true, permission: 'read' }),
          ],
        },
      },
      { match: /repository-permissions$/, method: 'PUT', body: { enforced: true, updatedAt: '', updatedBy: 'admin' } },
    ]);
    const user = userEvent.setup();

    const rows = (await screen.findAllByRole('row')).slice(1).map((row) => row.textContent);
    expect(rows[0]).toMatch(/old-ci.*releases.*Published.*12.*add/);
    expect(rows[2]).toMatch(/new-ci.*edit \(only to replace\)/);
    expect(rows[3]).toMatch(/Anonymous access.*Downloaded.*read/);

    await user.click(screen.getByRole('button', { name: 'Turn permissions on' }));
    expect(screen.getByText(/2 accounts will not be able to do what they did/)).toBeInTheDocument();
    expect(mock.calls.some((call) => call.method === 'PUT')).toBe(false);

    await user.click(screen.getAllByRole('button', { name: 'Turn permissions on' })[1]);
    await waitFor(() =>
      expect(mock.calls.find((call) => call.method === 'PUT')?.body).toEqual({ enforced: true }),
    );
  });

  it('is turned on without a question if nobody loses anything', async () => {
    const mock = mount('/admin/repository-permissions', adminToken(), [
      OFF,
      { match: '/preview', body: { since: '', coveredSince: '2026-12-26T10:00:00Z', losses: [] } },
      { match: /repository-permissions$/, method: 'PUT', body: {} },
    ]);

    expect(await screen.findByText(/The audit log only goes back to/)).toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole('button', { name: 'Turn permissions on' }));

    await waitFor(() => expect(mock.calls.some((call) => call.method === 'PUT')).toBe(true));
  });

  it.each(['/', '/admin/roles'])('is pointed out to an administrator on %s while it is off', async (path) => {
    mount(path, adminToken(), [OFF]);

    expect(await screen.findByRole('link', { name: /See who would lose access/ })).toHaveAttribute(
      'href',
      '/admin/repository-permissions',
    );
  });

  it('is nothing to bother anybody else with', async () => {
    const mock = mount('/', viewerToken(), [OFF]);

    expect(await screen.findByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
    expect(screen.queryByText(/not enforced/)).not.toBeInTheDocument();
    expect(mock.calls.some((call) => call.url.includes('repository-permissions'))).toBe(false);
  });
});

describe('the permissions of a role', () => {
  const ROLE = {
    id: 'team-a',
    name: 'Team A',
    description: '',
    source: 'default',
    readOnly: false,
    privileges: ['nx-repository-view-raw-files-read', 'nx-blobstores-all'],
    roles: [],
  };

  it('are ticked per repository and saved under their Nexus names', async () => {
    const mock = mount('/admin/roles', adminToken(), [
      { match: '/repositories', body: [repository('files'), repository('packages', {}, 'npm')] },
      { match: '/security/roles', method: 'GET', body: [ROLE] },
      { match: '/security/roles/team-a', method: 'PUT', body: ROLE },
    ]);
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Edit' }));

    expect(screen.getByRole('checkbox', { name: 'Read files' })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: 'Add files' })).not.toBeChecked();
    expect(screen.getByLabelText('Privilege by name')).toHaveValue('nx-blobstores-all');

    await user.click(screen.getByRole('checkbox', { name: 'Add files' }));
    const add = screen.getByLabelText('Add permissions for a repository');
    expect(within(add).queryByRole('option', { name: 'files' })).not.toBeInTheDocument();
    await user.selectOptions(add, 'All npm repositories');
    await user.click(screen.getByRole('checkbox', { name: 'Settings All npm repositories' }));
    await user.click(screen.getByRole('button', { name: 'Save Changes' }));

    await waitFor(() =>
      expect(mock.calls.find((call) => call.method === 'PUT')?.body).toMatchObject({
        privileges: [
          'nx-repository-view-raw-files-read',
          'nx-repository-view-raw-files-add',
          'nx-repository-view-npm-*-browse',
          'nx-repository-view-npm-*-read',
          'nx-repository-admin-npm-*-*',
          'nx-blobstores-all',
        ],
      }),
    );
  });
});

describe('what an account may not do is not offered', () => {
  const COMPONENT: Component = {
    id: 'c-1',
    repository: 'files',
    format: 'raw',
    group: '',
    name: 'a.txt',
    version: '',
    assets: [],
  };

  it('uploads only where the server allows it', async () => {
    mount('/upload', viewerToken(), [
      { match: '/repositories', body: [repository('closed'), repository('open', { upload: true })] },
    ]);

    expect(await screen.findByRole('option', { name: /open/ })).toBeInTheDocument();
    expect(screen.queryByRole('option', { name: /closed/ })).not.toBeInTheDocument();
  });

  it('says what is missing if that is nowhere', async () => {
    mount('/upload', viewerToken(), [{ match: '/repositories', body: [repository('closed')] }]);

    expect(await screen.findByText('No repository to upload to')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Create Repository' })).not.toBeInTheDocument();
  });

  it.each([true, false])('deletes components if the server allows it: %s', async (deleteArtifacts) => {
    mount('/browse/files/components/c-1', viewerToken(), [
      { match: '/repositories', body: [repository('files', { deleteArtifacts })] },
      { match: '/components/c-1', body: COMPONENT },
    ]);

    if (deleteArtifacts) {
      expect(await screen.findByRole('button', { name: /Delete component/ })).toBeInTheDocument();
    } else {
      expect(await screen.findByRole('heading', { name: 'a.txt' })).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: /Delete component/ })).not.toBeInTheDocument();
    }
  });

  it.each([true, false])('changes and deletes repositories if the server allows it: %s', async (allowed) => {
    mount('/admin/repositories/files', viewerToken(), [
      {
        match: '/repositories/files',
        body: repository('files', { changeSettings: allowed, deleteRepository: allowed, upload: allowed }),
      },
    ]);

    expect(await screen.findByRole('link', { name: 'Browse content' })).toBeInTheDocument();
    const page = within(screen.getByRole('main'));
    const offered = allowed ? 1 : 0;
    expect(page.queryAllByRole('link', { name: 'Edit' })).toHaveLength(offered);
    expect(page.queryAllByRole('link', { name: 'Upload' })).toHaveLength(offered);
    expect(page.queryAllByRole('button', { name: 'Delete repository' })).toHaveLength(offered);
  });

  it.each(['/', '/browse', '/upload', '/admin/repositories'])(
    'creates no repositories if the server does not allow it, on %s',
    async (path) => {
      const mock = mount(path, viewerToken(), [
        { match: '/repositories', body: [] },
        { match: '/security/users/me/permissions', body: { enforced: true, createRepositories: false } },
      ]);

      await waitFor(() => expect(mock.calls.some((call) => call.url.endsWith('/me/permissions'))).toBe(true));
      await waitFor(() =>
        expect(screen.queryByRole('link', { name: 'Create Repository' })).not.toBeInTheDocument(),
      );
      if (path !== '/upload') expect(await screen.findByText('No repositories for you yet')).toBeInTheDocument();
    },
  );
});

describe('changing the own password', () => {
  it('starts a new session, because it has ended the old one', async () => {
    const mock = mount('/account', viewerToken(), [
      { match: '/security/users/me', body: { userId: 'x', firstName: '', lastName: '', status: 'ACTIVE', roles: [] } },
      { match: '/me/change-password', method: 'PUT', status: 204 },
      { match: '/security/auth/login', method: 'POST', body: { token: adminToken() } },
    ]);
    const user = userEvent.setup();
    const fields = await waitFor(() => {
      const found = document.querySelectorAll<HTMLInputElement>('input[type="password"]');
      expect(found.length).toBeGreaterThanOrEqual(3);
      return found;
    });

    await user.type(fields[0], 'old-password');
    await user.type(fields[1], 'new-password');
    await user.type(fields[2], 'new-password');
    await user.click(screen.getByRole('button', { name: 'Change Password' }));

    await waitFor(() => expect(api.getToken()).toBe(adminToken()));
    expect(mock.calls.find((call) => call.url.endsWith('/auth/login'))?.body).toMatchObject({
      password: 'new-password',
    });
  });
});
