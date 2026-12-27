import { afterEach, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import App from '../../App';
import { api } from '../../api/client';
import { mockFetch } from '../../test/harness';
import { viewerToken } from '../../test/token';

const DOWNLOAD_URL = '/repository/maven-releases/org/example/lib/1.0/lib-1.0.jar';

afterEach(() => {
  vi.restoreAllMocks();
  api.setToken(null);
  localStorage.removeItem('user');
  window.history.pushState({}, '', '/');
});

/**
 * With anonymous access switched off, a plain link to the artifact is a request
 * without credentials, and the browser would ask a logged-in user for a password.
 */
it('hands the session to the browser when a download link is clicked', async () => {
  const token = viewerToken();
  window.history.pushState({}, '', '/browse/maven-releases/components/c-1');
  api.setToken(token);
  mockFetch([
    { match: '/security/auth/refresh', method: 'POST', body: { token } },
    { match: '/security/users/me', body: { userId: 'viewer', status: 'ACTIVE' } },
    { match: '/system/license', body: { licensed: false, activeUsers: 1, message: '' } },
    { match: '/status/check', body: { status: 'UP', version: '1.4.0', edition: 'community' } },
    {
      match: '/components/c-1',
      body: {
        id: 'c-1',
        repository: 'maven-releases',
        format: 'maven2',
        group: 'org.example',
        name: 'lib',
        version: '1.0',
        assets: [{ id: 'a-1', downloadUrl: DOWNLOAD_URL, path: 'org/example/lib/1.0/lib-1.0.jar', fileSize: 1 }],
      },
    },
  ]);
  render(<App />);
  const link = await screen.findByRole('link', { name: 'Download lib-1.0.jar' });
  expect(link).toHaveAttribute('href', DOWNLOAD_URL);
  const cookie = vi.spyOn(document, 'cookie', 'set');

  await userEvent.click(link);

  expect(cookie).toHaveBeenCalledExactlyOnceWith(
    `access_token=${token}; Path=/repository/; Max-Age=60; SameSite=Strict`,
  );
});
