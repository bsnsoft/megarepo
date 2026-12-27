import { describe, expect, it } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import RepositoryCreatePage from './RepositoryCreatePage';
import RepositoryEditPage from './RepositoryEditPage';
import { AuthProvider } from '../../auth/AuthContext';
import { mockFetch, renderPage } from '../../test/harness';

const FILES = {
  name: 'files',
  format: 'raw',
  type: 'HOSTED',
  url: '/repository/files',
  online: true,
  attributes: { storage: { writePolicy: 'ALLOW', strict: true } },
};

describe('write policy of a hosted repository', () => {
  it('is preset per format and sent when a repository is created', async () => {
    const mock = mockFetch([{ match: '/repositories', method: 'POST', status: 201, body: FILES }]);
    const user = userEvent.setup();
    renderPage(
      <AuthProvider>
        <RepositoryCreatePage />
      </AuthProvider>,
    );

    await user.click(await screen.findByRole('button', { name: /Raw \(Hosted\)/ }));
    expect(screen.getByLabelText('Write Policy')).toHaveValue('ALLOW');
    await user.click(screen.getByRole('button', { name: 'Back to Recipes' }));
    await user.click(screen.getByRole('button', { name: /npm \(Hosted\)/ }));
    expect(screen.getByLabelText('Write Policy')).toHaveValue('ALLOW_ONCE');
    expect(screen.getByLabelText('Write Policy')).toHaveAccessibleDescription(/never replaced/);

    await user.type(screen.getByLabelText('Repository Name'), 'npm-internal');
    await user.click(screen.getByRole('button', { name: /Create/ }));

    await waitFor(() => expect(mock.calls.some((call) => call.method === 'POST')).toBe(true));
    expect(mock.calls.find((call) => call.method === 'POST')?.body).toMatchObject({
      name: 'npm-internal',
      attributes: { storage: { writePolicy: 'ALLOW_ONCE' } },
    });
  });

  it('is not offered for a proxy', async () => {
    mockFetch([]);
    const user = userEvent.setup();
    renderPage(
      <AuthProvider>
        <RepositoryCreatePage />
      </AuthProvider>,
    );
    await user.click(await screen.findByRole('button', { name: /npm \(Proxy\)/ }));
    expect(screen.queryByLabelText('Write Policy')).toBeNull();
  });

  it('is changed on the edit page without losing other settings', async () => {
    const mock = mockFetch([{ match: '/repositories/files', body: FILES }]);
    const user = userEvent.setup();
    renderPage(<RepositoryEditPage />, {
      path: '/admin/repositories/files/edit',
      route: '/admin/repositories/:name/edit',
    });

    const field = await screen.findByLabelText('Write Policy');
    expect(field).toHaveValue('ALLOW');
    await user.selectOptions(field, 'Disable redeploy');
    await user.click(screen.getByRole('button', { name: 'Save Changes' }));

    await waitFor(() => expect(mock.calls.some((call) => call.method === 'PUT')).toBe(true));
    expect(mock.calls.find((call) => call.method === 'PUT')?.body).toEqual({
      online: true,
      attributes: { storage: { writePolicy: 'ALLOW_ONCE', strict: true } },
    });
  });
});
