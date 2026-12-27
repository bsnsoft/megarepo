import { describe, expect, it } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import SslCertificatesPage from './SslCertificatesPage';
import { mockFetch, renderPage } from '../../test/harness';

function certificate(subjectCn: string, trusted: boolean, expired: boolean) {
  return {
    id: subjectCn, pem: `pem of ${subjectCn}`, subjectCn, issuerCn: 'Corp CA', issuerOrg: 'Corp', fingerprint: `AA:${subjectCn}`,
    issuedOn: '2026-01-01T00:00:00Z', expiresOn: expired ? '2026-02-01T00:00:00Z' : '2099-01-01T00:00:00Z',
    createdAt: '2026-01-01T00:00:00Z', trusted, expired,
  };
}

function rowOf(subject: string): HTMLElement {
  return screen.getByText(subject).closest('tr') as HTMLElement;
}

describe('SslCertificatesPage', () => {
  it('tells which certificates count, and lets old ones be confirmed', async () => {
    const mock = mockFetch([
      { match: '/security/ssl/truststore', body: [certificate('new', true, false), certificate('old', false, false), certificate('gone', true, true)] },
      { match: '/security/ssl/truststore/old', method: 'PUT', body: certificate('old', true, false) },
    ]);
    renderPage(<SslCertificatesPage />);

    await screen.findByText('new');
    expect(within(rowOf('new')).getByText('Trusted')).toBeInTheDocument();
    expect(within(rowOf('gone')).getByText('Expired, not used')).toBeInTheDocument();
    expect(within(rowOf('old')).getByText('Not trusted')).toBeInTheDocument();
    await userEvent.click(within(rowOf('old')).getByRole('button', { name: 'Trust old' }));

    await waitFor(() => expect(mock.calls.find((call) => call.method === 'PUT')?.body).toEqual({ trusted: true }));
  });

  it('shows what a server offers before it is trusted', async () => {
    const mock = mockFetch([
      { match: '/security/ssl/truststore', body: [] },
      { match: '/security/ssl?host=nexus.corp.example&port=8443', body: [certificate('Corp Root', false, false)] },
      { match: '/security/ssl/truststore', method: 'POST', status: 201, body: certificate('Corp Root', true, false) },
    ]);
    renderPage(<SslCertificatesPage />);

    await userEvent.type(await screen.findByLabelText('From a server'), 'https://nexus.corp.example:8443/maven');
    await userEvent.click(screen.getByRole('button', { name: 'Show Certificates' }));
    expect(await screen.findByText('AA:Corp Root')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Trust Corp Root' }));

    await waitFor(() =>
      expect(mock.calls.find((call) => call.method === 'POST')?.body).toEqual({ pem: 'pem of Corp Root' }),
    );
  });
});
