import { afterEach, describe, expect, it } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import RepositoryEditPage from './RepositoryEditPage';
import { api } from '../../api/client';
import { AuthProvider } from '../../auth/AuthContext';
import { mockFetch, renderPage, type MockFetch } from '../../test/harness';
import { adminToken, viewerToken } from '../../test/token';

const REMOTE_URL = 'https://npm.example.com/registry/';

/** A proxy repository as the API returns it: the password is replaced by `passwordSet`. */
function setup(proxy: Record<string, unknown>, token = adminToken()): MockFetch {
  api.setToken(token);
  const repository = {
    name: 'npm-private',
    format: 'npm',
    type: 'PROXY',
    url: '/repository/npm-private',
    online: true,
    attributes: { proxy: { remoteUrl: REMOTE_URL, ...proxy } },
    componentCount: 0,
    assetCount: 0,
    totalSize: 0,
  };
  const mock = mockFetch([
    { match: '/repositories/npm-private', body: repository },
    { match: '/status/check', body: {} },
  ]);
  const page = (
    <AuthProvider>
      <RepositoryEditPage />
    </AuthProvider>
  );
  renderPage(page, {
    path: '/admin/repositories/npm-private/edit',
    route: '/admin/repositories/:name/edit',
  });
  return mock;
}

afterEach(() => api.setToken(null));

async function save(): Promise<void> {
  await userEvent.click(screen.getByRole('button', { name: 'Save Changes' }));
}

function puts(mock: MockFetch) {
  return mock.calls.filter((call) => call.method === 'PUT');
}

async function savedProxy(mock: MockFetch): Promise<Record<string, unknown>> {
  await save();
  await waitFor(() => expect(puts(mock)).toHaveLength(1));
  const body = puts(mock)[0].body as { attributes: { proxy: Record<string, unknown> } };
  return body.attributes.proxy;
}

describe('RepositoryEditPage routing rule', () => {
  const rules = [
    { name: 'no-internal', description: '', mode: 'BLOCK', matchers: ['/@acme/.*'], createdAt: '', repositories: [] },
  ];

  it('assigns a rule and takes it away again', async () => {
    const mock = setup({});
    mock.handlers.push({ match: '/routing-rules', body: rules });

    const field = await screen.findByLabelText('Routing Rule');
    await screen.findByRole('option', { name: 'no-internal' });
    await userEvent.selectOptions(field, 'no-internal');
    expect(screen.getByText('Never asks the upstream for: /@acme/.*')).toBeInTheDocument();
    expect(await savedProxy(mock)).toMatchObject({ routingRule: 'no-internal' });
  });

  it('keeps the stored rule when the list of rules cannot be loaded, and says so when it is removed', async () => {
    const mock = setup({ routingRule: 'no-internal' });

    const field = await screen.findByLabelText('Routing Rule');
    expect(field).toHaveValue('no-internal');
    await userEvent.selectOptions(field, '');
    expect(await savedProxy(mock)).toMatchObject({ routingRule: '' });
  });

  it('lets an account that manages the repository type the name, without asking for a list it may not have', async () => {
    const mock = setup({ routingRule: 'no-internal' }, viewerToken());

    const field = await screen.findByLabelText('Routing Rule');
    expect(field).toHaveValue('no-internal');
    expect(field).toHaveAccessibleDescription(/needs the administrator role/);
    await userEvent.clear(field);
    await userEvent.type(field, 'other-rule');

    expect(await savedProxy(mock)).toMatchObject({ routingRule: 'other-rule' });
    expect(mock.calls.some((call) => call.url.includes('/routing-rules'))).toBe(false);
  });
});

describe('RepositoryEditPage upstream credentials', () => {
  it('keeps a stored password it cannot see', async () => {
    const mock = setup({ username: 'bob', passwordSet: true });

    expect(await screen.findByLabelText('Username')).toHaveValue('bob');
    expect(screen.getByLabelText('Password')).toHaveValue('');
    expect(screen.getByText(/A password is stored/)).toBeInTheDocument();

    // Blank is what the backend reads as "unchanged".
    expect(await savedProxy(mock)).toMatchObject({ username: 'bob', password: '', remoteUrl: REMOTE_URL });
  });

  it('sends a new password', async () => {
    const mock = setup({ username: 'bob', passwordSet: true });

    await userEvent.type(await screen.findByLabelText('Password'), 'n3w');

    expect(await savedProxy(mock)).toMatchObject({ username: 'bob', password: 'n3w' });
  });

  it('removes the credentials when the username is cleared, and says so first', async () => {
    const mock = setup({ username: 'bob', passwordSet: true });

    await userEvent.clear(await screen.findByLabelText('Username'));
    expect(screen.getByText(/will be removed when you save/)).toBeInTheDocument();

    expect(await savedProxy(mock)).toMatchObject({ username: '', password: '' });
  });

  it('asks for the password again when the server changes, but not for another path', async () => {
    const mock = setup({ username: 'bob', passwordSet: true });
    const url = await screen.findByLabelText('Remote URL');

    await userEvent.clear(url);
    await userEvent.type(url, 'https://npm.example.com:443/other/');
    expect(screen.getByLabelText('Password')).not.toBeRequired();

    await userEvent.clear(url);
    await userEvent.type(url, 'https://elsewhere.example.com/registry/');
    expect(screen.getByLabelText('Password')).toBeRequired();
    expect(screen.getByText(/The server in the remote URL has changed/)).toBeInTheDocument();
    await save();
    expect(puts(mock)).toHaveLength(0);

    await userEvent.type(screen.getByLabelText('Password'), 'n3w');
    expect(await savedProxy(mock)).toMatchObject({ password: 'n3w' });
  });

  it('edits credentials of the older authentication block in place', async () => {
    const mock = setup({ authentication: { username: 'old', passwordSet: true } });

    expect(await screen.findByLabelText('Username')).toHaveValue('old');

    const proxy = await savedProxy(mock);
    expect(proxy.authentication).toEqual({ username: 'old', password: '' });
    expect(proxy).not.toHaveProperty('username');
  });

  it('removes the older authentication block as well', async () => {
    const mock = setup({ authentication: { username: 'old', passwordSet: true } });

    await userEvent.clear(await screen.findByLabelText('Username'));

    const proxy = await savedProxy(mock);
    expect(proxy).toMatchObject({ username: '' });
    expect(proxy).not.toHaveProperty('authentication');
  });

  it('has nothing to say about a password when none is stored', async () => {
    setup({});

    expect(await screen.findByLabelText('Password')).toHaveAttribute('placeholder', 'Optional');
    expect(screen.queryByText(/password is stored/i)).not.toBeInTheDocument();
  });
});

describe('RepositoryEditPage group order', () => {
  function repository(name: string, type: string, attributes: Record<string, unknown> = {}) {
    return { name, format: 'npm', type, url: '', online: true, attributes, componentCount: 0, assetCount: 0, totalSize: 0 };
  }

  function setupGroup(memberNames: string[]): MockFetch {
    const group = repository('npm-public', 'GROUP', { group: { memberNames, writableMember: 'npm-hosted' } });
    const mock = mockFetch([
      {
        match: /\/repositories$/,
        body: [group, repository('npm-proxy', 'PROXY'), repository('npm-hosted', 'HOSTED'), repository('npm-internal', 'HOSTED')],
      },
      { match: '/repositories/npm-public', body: group },
    ]);
    renderPage(<RepositoryEditPage />, {
      path: '/admin/repositories/npm-public/edit',
      route: '/admin/repositories/:name/edit',
    });
    return mock;
  }

  it('warns when a proxy comes before a hosted repository, and puts it right on request', async () => {
    const mock = setupGroup(['npm-hosted', 'npm-proxy', 'npm-internal']);

    expect(await screen.findByRole('status')).toHaveTextContent('npm-proxy is asked before a hosted repository.');
    await userEvent.click(screen.getByRole('button', { name: 'Move hosted repositories to the top' }));

    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    await save();
    await waitFor(() => expect(puts(mock)).toHaveLength(1));
    expect(puts(mock)[0].body).toMatchObject({
      attributes: {
        group: { memberNames: ['npm-hosted', 'npm-internal', 'npm-proxy'], writableMember: 'npm-hosted' },
      },
    });
  });

  it('says nothing when the hosted repositories come first', async () => {
    setupGroup(['npm-hosted', 'npm-internal', 'npm-proxy']);

    expect(await screen.findByText('Members (3)')).toBeInTheDocument();
    expect(await screen.findByText('All added')).toBeInTheDocument();
    expect(screen.queryByText(/is asked before/)).not.toBeInTheDocument();
  });
});
