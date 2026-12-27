import { describe, expect, it } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import UsersPage from './UsersPage';
import { mockFetch, renderPage, type MockFetch } from '../../test/harness';

/**
 * The dialogs used to send "active" and "disabled", which the login did not understand, and
 * to show "Active" for every account, because the server says "ACTIVE".
 */

function user(userId: string, status: string) {
  return {
    userId, firstName: 'First', lastName: 'Last', emailAddress: `${userId}@example.com`,
    source: 'default', status, readOnly: false, roles: [],
  };
}

async function open(...users: ReturnType<typeof user>[]): Promise<MockFetch> {
  const mock = mockFetch([
    { match: '/security/users', body: users },
    { match: '/security/users', method: 'POST', status: 201, body: {} },
    { match: '/security/users/', method: 'PUT', body: {} },
    { match: '/security/roles', body: [] },
  ]);
  renderPage(<UsersPage />);
  await screen.findByRole('button', { name: 'Create User' });
  return mock;
}

function sent(mock: MockFetch, method: string) {
  return mock.calls.find((call) => call.method === method)?.body as Record<string, unknown>;
}

describe('user status', () => {
  it.each([
    ['ACTIVE', 'Active'],
    ['DISABLED', 'Disabled'],
    ['LOCKED', 'Locked'],
    ['CHANGE_PASSWORD', 'Password Change Required'],
  ])('shows %s in the list and in the dialog, and does not change it on its own', async (status, label) => {
    const mock = await open(user('dora', status));
    const row = screen.getByText('dora').closest('tr')!;
    expect(within(row).getByText(label)).toBeInTheDocument();

    await userEvent.click(within(row).getByRole('button', { name: 'Edit' }));
    expect(screen.getByRole('combobox')).toHaveDisplayValue(label);
    await userEvent.click(screen.getByRole('button', { name: 'Save Changes' }));

    await waitFor(() => expect(sent(mock, 'PUT')).toMatchObject({ userId: 'dora', status }));
  });

  it('sends the chosen status in the form the server uses', async () => {
    const mock = await open(user('dora', 'DISABLED'));
    await userEvent.click(screen.getByRole('button', { name: 'Edit' }));

    await userEvent.selectOptions(screen.getByRole('combobox'), 'Active');
    await userEvent.click(screen.getByRole('button', { name: 'Save Changes' }));

    await waitFor(() => expect(sent(mock, 'PUT')).toMatchObject({ status: 'ACTIVE' }));
  });

  it('creates an account with the chosen status', async () => {
    const mock = await open();
    await userEvent.click(screen.getByRole('button', { name: 'Create User' }));
    await userEvent.type(screen.getByPlaceholderText('e.g. jdoe'), 'emil');
    await userEvent.type(screen.getByPlaceholderText('Minimum 8 characters'), 'a-password');
    await userEvent.type(screen.getByPlaceholderText('First name'), 'Emil');
    await userEvent.type(screen.getByPlaceholderText('Last name'), 'Test');
    await userEvent.selectOptions(screen.getByRole('combobox'), 'Disabled');
    await userEvent.click(screen.getByRole('button', { name: 'Create' }));

    await waitFor(() => expect(sent(mock, 'POST')).toMatchObject({ userId: 'emil', status: 'DISABLED' }));
  });
});

describe('roles from LDAP', () => {
  it('are told apart from those assigned by hand', async () => {
    await open({ ...user('jdoe', 'ACTIVE'), source: 'ldap', roles: ['devs', 'deployer'], externalRoles: ['devs'] } as never);

    expect(screen.getByText('devs')).toHaveTextContent('devs(LDAP)');
    expect(screen.getByText('deployer')).toHaveTextContent(/^deployer$/);
  });
});
