import { describe, expect, it } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import NetworkSettingsCard from './NetworkSettingsCard';
import { mockFetch, renderPage } from '../../test/harness';

const SETTINGS = {
  allowedPrivateNetworks: ['10.0.0.0/8'],
  approvedHttpProxies: [],
  trustedProxies: ['10.0.0.5'],
  configuredPrivateNetworks: ['192.168.7.0/24'],
  configuredTrustedProxies: ['127.0.0.0/8'],
  ignoredProxies: ['10.0.0.66'],
};

describe('NetworkSettingsCard', () => {
  it('sends only the list that was edited', async () => {
    const mock = mockFetch([
      { match: '/system/network', body: SETTINGS },
      { match: '/system/network', method: 'PUT', body: { ...SETTINGS, allowedPrivateNetworks: ['10.1.0.0/16', '10.2.0.0/16'] } },
    ]);
    renderPage(<NetworkSettingsCard />);

    const networks = await screen.findByLabelText('Allowed private networks');
    expect(screen.getByText(/ignored from 10\.0\.0\.66/)).toBeInTheDocument();
    expect(screen.getByText(/From the deployment: 192\.168\.7\.0\/24/)).toBeInTheDocument();
    await userEvent.clear(networks);
    await userEvent.type(networks, '10.1.0.0/16{enter}10.2.0.0/16{enter}');
    await userEvent.click(screen.getByRole('button', { name: 'Save Networks' }));

    await waitFor(() => expect(mock.calls.some((call) => call.method === 'PUT')).toBe(true));
    expect(mock.calls.find((call) => call.method === 'PUT')?.body).toEqual({
      allowedPrivateNetworks: ['10.1.0.0/16', '10.2.0.0/16'],
    });
    await waitFor(() => expect(networks).toHaveValue('10.1.0.0/16\n10.2.0.0/16'));
  });
});
