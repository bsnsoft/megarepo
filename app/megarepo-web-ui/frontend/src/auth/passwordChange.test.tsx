import { afterEach, describe, expect, it } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import App from '../App';
import { api } from '../api/client';
import { mockFetch, type MockFetch, type RouteHandler } from '../test/harness';
import { adminToken } from '../test/token';

/**
 * An account with an initial password gets nowhere before it has a new one.
 *
 * The whole app is mounted, because what matters is that no route, no reload and no
 * failed request leads past the question.
 */

const HEADING = 'Choose a new password';
const CHANGE = '/security/users/me/change-password';

function account(status: string) {
  return { userId: 'admin', firstName: 'Admin', lastName: 'User', status, roles: ['nx-admin'] };
}

function mount(path: string, handlers: RouteHandler[], token: string | null = adminToken()): MockFetch {
  window.history.pushState({}, '', path);
  api.setToken(token);
  const mock = mockFetch([
    { match: '/security/auth/', method: 'POST', body: { token: adminToken() } },
    { match: '/status/check', body: { status: 'UP', version: '1.0.0', edition: 'MegaRepo' } },
    { match: '/security/users/me', body: account('CHANGE_PASSWORD') },
    { match: CHANGE, method: 'PUT', status: 204 },
    { match: '/repositories', body: [] },
    { match: '/system/license', body: { licensed: false, activeUsers: 1, message: '' } },
    ...handlers,
  ]);
  render(<App />);
  return mock;
}

/** Requests of the application behind the form, as opposed to the session's own. */
function appRequests(mock: MockFetch): string[] {
  return mock.calls
    .map((call) => call.url)
    .filter((url) => !/\/security\/auth\/|\/status\/check|\/security\/users\/me/.test(url));
}

async function fillIn(current: string, next: string, repeated = next) {
  const user = userEvent.setup();
  await user.type(await screen.findByLabelText('Current password'), current);
  await user.type(screen.getByLabelText('New password'), next);
  await user.type(screen.getByLabelText('Repeat new password'), repeated);
  await user.click(screen.getByRole('button', { name: 'Change password' }));
}

afterEach(() => {
  api.setToken(null);
  localStorage.removeItem('user');
  window.history.pushState({}, '', '/');
});

describe('account that has to change its password', () => {
  it('is asked right after logging in', async () => {
    const mock = mount('/login', [], null);
    const user = userEvent.setup();

    await user.type(await screen.findByLabelText('Username'), 'admin');
    await user.type(screen.getByLabelText('Password'), 'initial-password');
    await user.click(screen.getByRole('button', { name: 'Sign In' }));

    expect(await screen.findByRole('heading', { name: HEADING })).toBeInTheDocument();
    expect(appRequests(mock)).toEqual([]);
  });

  it.each(['/', '/browse', '/search', '/account', '/admin/users', '/admin/repositories', '/no-such-page'])(
    'is asked instead of being shown %s',
    async (path) => {
      const mock = mount(path, []);

      expect(await screen.findByRole('heading', { name: HEADING })).toBeInTheDocument();
      expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
      expect(screen.queryByRole('link')).not.toBeInTheDocument();
      expect(appRequests(mock)).toEqual([]);
    },
  );

  it('gets the page it asked for once the password is changed', async () => {
    const mock = mount('/admin/repositories', []);

    await fillIn('initial-password', 'a-password-of-my-own');

    expect(await screen.findByRole('heading', { name: 'Repositories' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: HEADING })).not.toBeInTheDocument();
    expect(mock.calls.find((call) => call.url.endsWith(CHANGE))?.body).toEqual({
      currentPassword: 'initial-password',
      password: 'a-password-of-my-own',
    });
  });

  it('stays there, with its input, when the server refuses the password', async () => {
    const message = 'The new password must be different from the current one';
    mount('/', [{ match: CHANGE, method: 'PUT', status: 400, body: { status: 400, message } }]);

    await fillIn('initial-password', 'initial-password');

    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(screen.getByLabelText('New password')).toHaveValue('initial-password');
    expect(screen.getByRole('button', { name: 'Change password' })).toBeEnabled();
  });

  it.each([
    ['too short', 'short', 'short', /at least 8 characters/],
    ['repeated differently', 'a-password-of-my-own', 'a-password-of-my-pwn', /not the same/],
  ])('is told when the new password is %s, without a request', async (_, next, repeated, message) => {
    const mock = mount('/', []);

    await fillIn('initial-password', next, repeated);

    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(mock.calls.some((call) => call.url.endsWith(CHANGE))).toBe(false);
  });

  it('can sign out instead', async () => {
    mount('/', []);

    await userEvent.setup().click(await screen.findByRole('button', { name: 'Sign out' }));

    expect(await screen.findByLabelText('Username')).toBeInTheDocument();
    expect(api.getToken()).toBeNull();
  });
});

describe('when the account cannot be loaded', () => {
  it('shows the error rather than the application, and asks again on retry', async () => {
    const mock = mount('/', [
      {
        match: '/security/users/me',
        method: 'GET',
        responses: [{ status: 500, body: { status: 500, message: 'database is down' } }, { body: account('CHANGE_PASSWORD') }],
      },
    ]);

    expect(await screen.findByText('database is down')).toBeInTheDocument();
    expect(appRequests(mock)).toEqual([]);

    await userEvent.setup().click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('heading', { name: HEADING })).toBeInTheDocument();
  });
});

describe('any other account', () => {
  it('is not asked', async () => {
    mount('/admin/repositories', [{ match: '/security/users/me', body: account('ACTIVE') }]);

    expect(await screen.findByRole('heading', { name: 'Repositories' })).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('heading', { name: HEADING })).not.toBeInTheDocument());
  });
});
