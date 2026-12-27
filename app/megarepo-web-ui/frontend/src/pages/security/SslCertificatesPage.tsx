import { useState } from 'react';
import { api } from '../../api/client';
import Badge from '../../components/Badge';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import DataTable, { type Column } from '../../components/DataTable';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { SslCertificateXO } from '../../types/api';

const DAY = 24 * 60 * 60 * 1000;

export default function SslCertificatesPage() {
  const { showToast } = useToast();
  const certificates = useLoad(() => api.get<SslCertificateXO[]>('/security/ssl/truststore'), []);
  const [deleting, setDeleting] = useState<SslCertificateXO | null>(null);

  async function handleDelete(certificate: SslCertificateXO) {
    try {
      await api.delete(`/security/ssl/truststore/${certificate.id}`);
      showToast('success', `Certificate "${certificate.subjectCommonName}" deleted`);
      setDeleting(null);
      await certificates.reload();
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to delete certificate'));
    }
  }

  const columns: Column<SslCertificateXO>[] = [
    { key: 'subjectCommonName', label: 'Subject', sortable: true, wrap: true },
    { key: 'issuerCommonName', label: 'Issuer', sortable: true, wrap: true },
    {
      key: 'fingerprint',
      label: 'Fingerprint',
      render: (certificate) => (
        <code className="font-mono text-xs" title={certificate.fingerprint}>
          {certificate.fingerprint?.slice(0, 20)}
        </code>
      ),
    },
    {
      key: 'expiresOn',
      label: 'Expires',
      sortable: true,
      sortType: 'date',
      render: (certificate) => <Expiry expiresOn={certificate.expiresOn} />,
    },
    {
      key: '_actions',
      label: '',
      text: () => '',
      render: (certificate) => (
        <span className="flex justify-end">
          <Button
            size="sm"
            variant="danger"
            aria-label={`Delete certificate ${certificate.subjectCommonName}`}
            onClick={() => setDeleting(certificate)}
          >
            Delete
          </Button>
        </span>
      ),
    },
  ];

  return (
    <Page title="SSL Certificates" description="Certificates that were added over the API.">
      <div className="space-y-4">
        <Notice tone="warning" title="These certificates are stored, but not used yet">
          <p>
            Connections to upstreams trust what the Java runtime of the server trusts. If an upstream has a certificate
            of your own certificate authority, import that into a Java trust store and start MegaRepo with:
          </p>
          <code className="mt-1.5 block break-all font-mono text-xs">
            JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=/path/to/truststore.p12
            -Djavax.net.ssl.trustStorePassword=..."
          </code>
        </Notice>
        <Card padded={false}>
          <Loadable source={certificates} what="certificates">
            {(data) => (
              <DataTable
                columns={columns}
                data={data}
                keyField="id"
                searchable={data.length > 10}
                emptyMessage="No certificates have been added."
              />
            )}
          </Loadable>
        </Card>
      </div>
      {/* Confirmation: the certificate has to be fetched again to undo it. */}
      {deleting && (
        <ConfirmDialog
          open
          title={`Delete certificate ${deleting.subjectCommonName}?`}
          message={<p>No connection depends on it.</p>}
          confirmLabel="Delete certificate"
          cancelLabel="Keep certificate"
          onConfirm={() => handleDelete(deleting)}
          onCancel={() => setDeleting(null)}
        />
      )}
    </Page>
  );
}

function Expiry({ expiresOn }: { expiresOn: string }) {
  const remaining = new Date(expiresOn).getTime() - Date.now();
  return (
    <span className="inline-flex items-center gap-2">
      {new Date(expiresOn).toLocaleDateString()}
      {remaining < 0 ? (
        <Badge variant="danger">Expired</Badge>
      ) : (
        remaining < 30 * DAY && <Badge variant="warning">Expires soon</Badge>
      )}
    </span>
  );
}
