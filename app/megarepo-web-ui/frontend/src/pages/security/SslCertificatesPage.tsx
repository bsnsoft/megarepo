import { useState } from 'react';
import { api } from '../../api/client';
import Badge from '../../components/Badge';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import DataTable, { type Column } from '../../components/DataTable';
import { Field, TextArea, TextInput } from '../../components/Field';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage, formatDate } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { SslCertificateXO } from '../../types/api';

const THIRTY_DAYS = 30 * 24 * 60 * 60 * 1000;
const TRUSTSTORE = '/security/ssl/truststore';

function State({ certificate }: { certificate: SslCertificateXO }) {
  if (certificate.expired) return <Badge variant="danger">Expired, not used</Badge>;
  if (!certificate.trusted) return <Badge variant="warning">Not trusted</Badge>;
  return new Date(certificate.expiresOn).getTime() - Date.now() < THIRTY_DAYS ? (
    <Badge variant="warning">Trusted, expires soon</Badge>
  ) : (
    <Badge variant="success">Trusted</Badge>
  );
}

export default function SslCertificatesPage() {
  const { showToast } = useToast();
  const certificates = useLoad(() => api.get<SslCertificateXO[]>(TRUSTSTORE), []);
  const [deleting, setDeleting] = useState<SslCertificateXO | null>(null);
  const [busy, setBusy] = useState(false);

  async function setTrusted(certificate: SslCertificateXO, trusted: boolean) {
    setBusy(true);
    try {
      await api.put(`${TRUSTSTORE}/${certificate.id}`, { trusted });
      showToast('success', `Certificate "${certificate.subjectCn}" is ${trusted ? 'trusted' : 'not trusted any more'}`);
      await certificates.reload();
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to change the certificate'));
    } finally {
      setBusy(false);
    }
  }

  async function handleDelete(certificate: SslCertificateXO) {
    try {
      await api.delete(`${TRUSTSTORE}/${certificate.id}`);
      showToast('success', `Certificate "${certificate.subjectCn}" deleted`);
      setDeleting(null);
      await certificates.reload();
    } catch (error) {
      showToast('error', errorMessage(error, 'Failed to delete the certificate'));
    }
  }

  const columns: Column<SslCertificateXO>[] = [
    {
      key: 'subjectCn',
      label: 'Subject',
      sortable: true,
      wrap: true,
      render: (certificate) => <span className="font-medium text-gray-950">{certificate.subjectCn}</span>,
    },
    {
      key: 'issuerCn',
      label: 'Issuer',
      sortable: true,
      wrap: true,
      render: (certificate) => [certificate.issuerCn, certificate.issuerOrg].filter(Boolean).join(', '),
    },
    {
      key: 'fingerprint',
      label: 'Fingerprint (SHA-256)',
      wrap: true,
      render: (certificate) => <code className="break-all font-mono text-xs">{certificate.fingerprint}</code>,
    },
    {
      key: 'expiresOn',
      label: 'Expires',
      sortable: true,
      sortType: 'date',
      render: (certificate) => formatDate(certificate.expiresOn),
    },
    { key: 'trusted', label: 'State', text: () => '', render: (certificate) => <State certificate={certificate} /> },
    {
      key: '_actions',
      label: '',
      text: () => '',
      render: (certificate) => (
        <span className="flex justify-end gap-1.5">
          {!certificate.expired && (
            <Button
              size="sm"
              disabled={busy}
              aria-label={`${certificate.trusted ? 'Stop trusting' : 'Trust'} ${certificate.subjectCn}`}
              onClick={() => void setTrusted(certificate, !certificate.trusted)}
            >
              {certificate.trusted ? 'Stop trusting' : 'Trust'}
            </Button>
          )}
          <Button
            size="sm"
            variant="danger"
            aria-label={`Delete ${certificate.subjectCn}`}
            onClick={() => setDeleting(certificate)}
          >
            Delete
          </Button>
        </span>
      ),
    },
  ];

  return (
    <Page
      title="SSL Certificates"
      description="Certificates MegaRepo accepts from other servers, in addition to those of the public certificate authorities. Changes apply at once to upstreams, LDAP, S3 and the vulnerability feeds."
    >
      <div className="space-y-4">
        {certificates.data?.some((certificate) => !certificate.trusted && !certificate.expired) && (
          <Notice tone="warning">
            Certificates that were added before version 0.12.0 never had an effect. Compare their fingerprints, then
            trust the ones you need and delete the others.
          </Notice>
        )}
        <Card padded={false}>
          <Loadable source={certificates} what="certificates">
            {(data) => (
              <DataTable
                columns={columns}
                data={data}
                keyField="id"
                defaultSortKey="subjectCn"
                searchable={data.length > 0}
                searchPlaceholder="Filter certificates"
                emptyMessage="No certificates added. MegaRepo accepts those of the public certificate authorities."
              />
            )}
          </Loadable>
        </Card>
        <AddCertificate onAdded={() => void certificates.reload()} />
      </div>
      {/* Confirmation: whatever needs the certificate stops working at once, and its PEM is gone. */}
      {deleting && (
        <ConfirmDialog
          open
          title={`Delete the certificate ${deleting.subjectCn}?`}
          message={<p>Connections to servers that need it will fail.</p>}
          confirmLabel="Delete certificate"
          cancelLabel="Keep certificate"
          onConfirm={() => handleDelete(deleting)}
          onCancel={() => setDeleting(null)}
        />
      )}
    </Page>
  );
}

function AddCertificate({ onAdded }: { onAdded: () => void }) {
  const { showToast } = useToast();
  const [server, setServer] = useState('');
  const [offered, setOffered] = useState<SslCertificateXO[]>([]);
  const [pem, setPem] = useState('');
  const [errors, setErrors] = useState<{ server?: string; pem?: string }>({});
  const [busy, setBusy] = useState<'server' | 'pem' | null>(null);

  async function look() {
    const [, host, port] = /^(?:https:\/\/)?(\[[^\]]+\]|[^:/]+)(?::(\d+))?/.exec(server.trim()) ?? [];
    setErrors({});
    setOffered([]);
    if (!host) {
      setErrors({ server: 'Enter the name of a server.' });
      return;
    }
    setBusy('server');
    try {
      setOffered(
        await api.get<SslCertificateXO[]>(`/security/ssl?host=${encodeURIComponent(host)}&port=${port ?? 443}`),
      );
    } catch (error) {
      setErrors({ server: errorMessage(error, 'The certificates of the server could not be fetched.') });
    } finally {
      setBusy(null);
    }
  }

  async function add(certificate: string, from: 'server' | 'pem') {
    setErrors({});
    if (!certificate.trim()) {
      setErrors({ pem: 'Paste the certificate, from -----BEGIN CERTIFICATE----- to -----END CERTIFICATE-----.' });
      return;
    }
    setBusy(from);
    try {
      await api.post(TRUSTSTORE, { pem: certificate });
      if (from === 'pem') setPem('');
      setOffered([]);
      showToast('success', 'Certificate trusted');
      onAdded();
    } catch (error) {
      setErrors({ [from]: errorMessage(error, 'The certificate could not be added.') });
    } finally {
      setBusy(null);
    }
  }

  return (
    <Card title="Add a certificate">
      <div className="space-y-6">
        <form
          noValidate
          onSubmit={(event) => {
            event.preventDefault();
            void look();
          }}
        >
          <Field label="From a server" error={errors.server}>
            {(field) => (
              <div className="flex flex-wrap gap-2">
                <TextInput
                  {...field}
                  className="w-full sm:w-80"
                  value={server}
                  placeholder="nexus.corp.example.com:8443"
                  onChange={(event) => setServer(event.target.value)}
                />
                <Button type="submit" busy={busy === 'server'}>
                  Show Certificates
                </Button>
              </div>
            )}
          </Field>
          {offered.length > 0 && (
            <>
              <ul className="mt-3 divide-y divide-gray-100 rounded-md border border-gray-200">
                {offered.map((certificate) => (
                  <li key={certificate.fingerprint} className="flex items-start justify-between gap-4 px-3 py-2 text-sm">
                    <div className="min-w-0">
                      <span className="font-medium text-gray-950">{certificate.subjectCn}</span>
                      <span className="text-gray-600"> issued by {certificate.issuerCn}</span>
                      <code className="block break-all font-mono text-xs text-gray-700">{certificate.fingerprint}</code>
                    </div>
                    {certificate.trusted ? (
                      <Badge variant="success">Trusted</Badge>
                    ) : (
                      <Button
                        size="sm"
                        disabled={busy !== null}
                        aria-label={`Trust ${certificate.subjectCn}`}
                        onClick={() => void add(certificate.pem, 'server')}
                      >
                        Trust
                      </Button>
                    )}
                  </li>
                ))}
              </ul>
              <p className="mt-2 max-w-3xl text-xs text-gray-600">
                Anybody on the way could have sent these. Compare the fingerprint with one you got from the operator of
                the server. The last one is usually the certificate authority, which stays the same when the server gets
                a new certificate.
              </p>
            </>
          )}
        </form>
        <form
          noValidate
          className="max-w-3xl"
          onSubmit={(event) => {
            event.preventDefault();
            void add(pem, 'pem');
          }}
        >
          <Field label="As PEM" error={errors.pem}>
            {(field) => (
              <TextArea
                {...field}
                className="w-full font-mono"
                rows={4}
                value={pem}
                placeholder="-----BEGIN CERTIFICATE-----"
                spellCheck={false}
                onChange={(event) => setPem(event.target.value)}
              />
            )}
          </Field>
          <Button type="submit" className="mt-2" busy={busy === 'pem'}>
            Trust Certificate
          </Button>
        </form>
      </div>
    </Card>
  );
}
