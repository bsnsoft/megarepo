import { describe, expect, it } from 'vitest';
import { screen } from '@testing-library/react';
import RepositoryDetailPage from './RepositoryDetailPage';
import { AuthProvider } from '../../auth/AuthContext';
import { mockFetch, renderPage } from '../../test/harness';

function setup(upstreamOutage: string | null) {
  mockFetch([
    {
      match: '/repositories/maven-central',
      body: {
        name: 'maven-central',
        format: 'maven2',
        type: 'PROXY',
        url: '/repository/maven-central',
        online: true,
        attributes: { proxy: { remoteUrl: 'https://repo1.maven.org/maven2/' } },
        componentCount: 0,
        assetCount: 0,
        totalSize: 0,
        upstreamOutage,
      },
    },
  ]);
  renderPage(
    <AuthProvider>
      <RepositoryDetailPage />
    </AuthProvider>,
    { path: '/admin/repositories/maven-central', route: '/admin/repositories/:name' },
  );
}

describe('RepositoryDetailPage upstream state', () => {
  it('says why the upstream is skipped', async () => {
    setup('it does not accept connections (timeout)');

    expect(await screen.findByRole('status')).toHaveTextContent(
      'Upstream unavailable: it does not accept connections (timeout).',
    );
  });

  it('says nothing while the upstream answers', async () => {
    setup(null);

    expect(await screen.findByText('Online')).toBeInTheDocument();
    expect(screen.queryByText(/Upstream unavailable/)).not.toBeInTheDocument();
  });
});
