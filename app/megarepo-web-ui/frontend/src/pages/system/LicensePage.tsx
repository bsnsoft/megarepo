import { useState } from 'react';
import { api } from '../../api/client';
import Badge from '../../components/Badge';
import Button, { buttonClass } from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import Icon from '../../components/Icon';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card, Fact, Facts } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { LicenseStatus } from '../../types/api';

const EDITIONS = [
  {
    name: 'Community Edition',
    price: 'Free',
    features: [
      'All repository formats: Maven, npm, PyPI, NuGet, Docker and Raw',
      'Hosted, proxy, and group repositories',
      'Full-text search',
      'RBAC and user management',
      'Up to 50 active users',
    ],
  },
  {
    name: 'Business Edition',
    price: '600 EUR/year',
    features: [
      'Everything in Community Edition',
      'Unlimited active users',
      'Priority email support',
      'Flat fee, no per-seat pricing',
      'LDAP/Active Directory integration',
    ],
  },
];

export default function LicensePage() {
  const { showToast } = useToast();
  const license = useLoad(() => api.get<LicenseStatus>('/system/license'), []);
  const [removing, setRemoving] = useState(false);

  async function handleRemove() {
    try {
      await api.delete('/system/license');
      showToast('success', 'License removed');
      setRemoving(false);
      await license.reload();
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to remove license'));
    }
  }

  return (
    <Page
      narrow
      title="License"
      description="The edition this installation runs as."
      actions={
        license.data?.licensed && (
          <Button variant="danger" onClick={() => setRemoving(true)}>
            Remove License
          </Button>
        )
      }
    >
      <Loadable source={license} what="the license status">
        {(data) => (
          <div className="space-y-4">
            {data.requiresPurchase && (
              <Notice
                tone="warning"
                title="More users than the Community Edition covers"
                action={
                  <a className={buttonClass()} href="https://bsnsoft.de/megarepo" target="_blank" rel="noopener noreferrer">
                    Get a License
                    <Icon name="external" size={13} />
                  </a>
                }
              >
                {data.message}
              </Notice>
            )}
            <Card title="Status">
              <Facts>
                <Fact label="Edition">
                  <Badge variant={data.licensed ? 'success' : 'default'}>
                    {data.licensed ? 'Business Edition' : 'Community Edition'}
                  </Badge>
                </Fact>
                {data.licensed && (
                  <>
                    <Fact label="Licensed to">{data.company ?? '–'}</Fact>
                    <Fact label="Email">{data.email ?? '–'}</Fact>
                    <Fact label="Issued">{data.issuedAt ? new Date(data.issuedAt).toLocaleDateString() : '–'}</Fact>
                  </>
                )}
                <Fact label="Active users">
                  {data.activeUsers} in the last 30 days{data.licensed ? '' : ', up to 50 are covered'}
                </Fact>
              </Facts>
            </Card>
            <Upload licensed={data.licensed} onUploaded={license.setData} />
            <Card title="Editions">
              <div className="grid gap-6 md:grid-cols-2">
                {EDITIONS.map((edition, index) => (
                  <section key={edition.name}>
                    <h3 className="mb-2 flex flex-wrap items-center gap-2 text-sm font-semibold text-gray-900">
                      {edition.name}
                      <Badge>{edition.price}</Badge>
                      {data.licensed === (index === 1) && <span className="font-normal text-gray-600">In use</span>}
                    </h3>
                    <ul className="space-y-1.5 text-sm text-gray-700">
                      {edition.features.map((feature) => (
                        <li key={feature} className="flex gap-2">
                          <Icon name="check" size={15} className="mt-0.5 text-emerald-700" />
                          {feature}
                        </li>
                      ))}
                    </ul>
                  </section>
                ))}
              </div>
            </Card>
          </div>
        )}
      </Loadable>
      {/* Confirmation: without the license file it cannot be undone. */}
      <ConfirmDialog
        open={removing}
        title="Remove the license?"
        message={
          <p>
            MegaRepo goes back to the Community Edition, which covers 50 active users. Keep the license file if you want
            to install it again.
          </p>
        }
        confirmLabel="Remove License"
        cancelLabel="Keep License"
        onConfirm={handleRemove}
        onCancel={() => setRemoving(false)}
      />
    </Page>
  );
}

function Upload({ licensed, onUploaded }: { licensed: boolean; onUploaded: (license: LicenseStatus) => void }) {
  const { showToast } = useToast();
  const [uploading, setUploading] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  async function upload(file: File) {
    setUploading(true);
    setFailure(null);
    try {
      const bytes = Array.from(new Uint8Array(await file.arrayBuffer()));
      onUploaded(await api.post<LicenseStatus>('/system/license', bytes));
      showToast('success', 'License installed');
    } catch (error) {
      setFailure(errorMessage(error, 'The license could not be installed.'));
    } finally {
      setUploading(false);
    }
  }

  return (
    <Card title={licensed ? 'Replace License' : 'Install License'}>
      <div className="space-y-3">
        {failure && (
          <Notice tone="danger" title="The license was not accepted">
            {failure}
          </Notice>
        )}
        <div className="flex flex-wrap items-center gap-3 text-sm text-gray-700">
          <input
            id="license-file"
            type="file"
            accept=".license"
            className="peer sr-only"
            disabled={uploading}
            onChange={(event) => {
              const file = event.target.files?.[0];
              event.target.value = '';
              if (file) void upload(file);
            }}
          />
          <label
            htmlFor="license-file"
            className={`${buttonClass()} cursor-pointer peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-blue-600`}
          >
            {uploading ? 'Installing' : 'Choose license file'}
          </label>
          The .license file you received by email.
        </div>
      </div>
    </Card>
  );
}
