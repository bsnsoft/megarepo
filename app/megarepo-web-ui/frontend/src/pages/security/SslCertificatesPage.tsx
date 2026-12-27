import { useCallback, useEffect, useState } from 'react';
import { api } from '../../api/client';
import LoadingSpinner from '../../components/LoadingSpinner';
import Badge from '../../components/Badge';
import ErrorState from '../../components/ErrorState';
import ConfirmDialog from '../../components/ConfirmDialog';
import { useToast } from '../../components/Toast';
import type { SslCertificateXO } from '../../types/api';

const THIRTY_DAYS = 30 * 24 * 60 * 60 * 1000;

const primaryButton =
  'inline-flex items-center px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white text-sm font-medium rounded-md transition-colors disabled:opacity-50 disabled:cursor-not-allowed';
const smallButton =
  'inline-flex items-center px-3 py-1 bg-white border border-gray-200 hover:bg-gray-50 text-gray-700 text-xs font-medium rounded-md transition-colors';
const heading = 'text-left px-4 py-3 text-xs font-semibold text-gray-500 uppercase tracking-wider';
const input =
  'px-3 py-2 border border-gray-300 rounded-md text-sm text-gray-700 bg-white placeholder:text-gray-400 focus:outline-none focus:border-blue-600 focus:ring-1 focus:ring-blue-600';

function message(error: unknown, fallback: string): string {
  return error instanceof Error ? error.message : fallback;
}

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
  const [certificates, setCertificates] = useState<SslCertificateXO[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<SslCertificateXO | null>(null);
  const [server, setServer] = useState('');
  const [offered, setOffered] = useState<SslCertificateXO[]>([]);
  const [pem, setPem] = useState('');
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    setError(null);
    return api
      .get<SslCertificateXO[]>('/security/ssl/truststore')
      .then(setCertificates)
      .catch((err) => setError(message(err, 'Failed to load certificates')));
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function run(action: () => Promise<unknown>, success: string | null, failure: string) {
    setBusy(true);
    try {
      await action();
      if (success) showToast('success', success);
      await load();
    } catch (err) {
      showToast('error', message(err, failure));
    } finally {
      setBusy(false);
    }
  }

  function look() {
    const [, host, port] = /^(?:https:\/\/)?(\[[^\]]+\]|[^:/]+)(?::(\d+))?/.exec(server.trim()) ?? [];
    if (!host) {
      showToast('error', 'Enter the name of a server');
      return;
    }
    void run(
      async () =>
        setOffered(
          await api.get<SslCertificateXO[]>(`/security/ssl?host=${encodeURIComponent(host)}&port=${port ?? 443}`),
        ),
      null,
      'Failed to fetch the certificates of the server',
    );
  }

  function add(certificate: string) {
    void run(
      async () => {
        await api.post('/security/ssl/truststore', { pem: certificate });
        setPem('');
        setOffered([]);
      },
      'Certificate trusted',
      'Failed to add the certificate',
    );
  }

  function setTrusted(certificate: SslCertificateXO, trusted: boolean) {
    void run(
      () => api.put(`/security/ssl/truststore/${certificate.id}`, { trusted }),
      `Certificate "${certificate.subjectCn}" is ${trusted ? 'trusted' : 'not trusted any more'}`,
      'Failed to change the certificate',
    );
  }

  if (error) return <ErrorState title="Failed to load certificates" message={error} onRetry={() => void load()} />;
  if (!certificates) {
    return (
      <div className="flex justify-center items-center py-20">
        <LoadingSpinner message="Loading certificates..." />
      </div>
    );
  }

  return (
    <div className="p-6 sm:p-8 max-w-7xl space-y-6">
      <div>
        <h1 className="text-2xl font-semibold text-gray-950">SSL Certificates</h1>
        <p className="text-sm text-gray-500 mt-1">
          Certificates MegaRepo accepts from other servers, in addition to those of the public certificate
          authorities. Changes apply at once to upstreams, LDAP, S3 and the vulnerability feeds.
        </p>
      </div>

      {certificates.some((certificate) => !certificate.trusted && !certificate.expired) && (
        <div className="rounded-md bg-amber-50 border border-amber-200 px-4 py-3 text-sm text-amber-900">
          Certificates that were added before version 0.12.0 never had an effect. Compare their fingerprints, then
          trust the ones you need and delete the others.
        </div>
      )}

      <div className="bg-white rounded-lg border border-gray-200 overflow-x-auto">
        <table className="w-full min-w-[700px]">
          <thead className="bg-gray-50 border-b border-gray-200">
            <tr>
              <th className={heading}>Subject</th>
              <th className={heading}>Issuer</th>
              <th className={heading}>Fingerprint (SHA-256)</th>
              <th className={heading}>Expires</th>
              <th className={heading}>State</th>
              <th className={heading}></th>
            </tr>
          </thead>
          <tbody className="divide-y divide-gray-100">
            {certificates.length === 0 && (
              <tr>
                <td colSpan={6} className="px-4 py-6 text-sm text-gray-500">
                  No certificates added. MegaRepo accepts those of the public certificate authorities.
                </td>
              </tr>
            )}
            {certificates.map((certificate) => (
              <tr key={certificate.id}>
                <td className="px-4 py-3 text-sm font-medium text-gray-900">{certificate.subjectCn}</td>
                <td className="px-4 py-3 text-sm text-gray-700">
                  {[certificate.issuerCn, certificate.issuerOrg].filter(Boolean).join(', ')}
                </td>
                <td className="px-4 py-3">
                  <code className="text-xs font-mono text-gray-600 break-all">{certificate.fingerprint}</code>
                </td>
                <td className="px-4 py-3 text-xs text-gray-700 tabular-nums">
                  {new Date(certificate.expiresOn).toLocaleDateString()}
                </td>
                <td className="px-4 py-3">
                  <State certificate={certificate} />
                </td>
                <td className="px-4 py-3">
                  <div className="flex gap-2 justify-end">
                    {!certificate.expired && (
                      <button
                        className={smallButton}
                        disabled={busy}
                        onClick={() => setTrusted(certificate, !certificate.trusted)}
                      >
                        {certificate.trusted ? 'Stop trusting' : 'Trust'}
                      </button>
                    )}
                    <button className={`${smallButton} text-red-600`} onClick={() => setDeleting(certificate)}>
                      Delete
                    </button>
                  </div>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div className="bg-white rounded-lg border border-gray-200 p-6 space-y-5">
        <h2 className="text-sm font-semibold text-gray-700">Add a Certificate</h2>
        <div>
          <label htmlFor="server" className="block text-sm font-medium text-gray-700 mb-1.5">
            From a server
          </label>
          <div className="flex gap-2">
            <input
              id="server"
              type="text"
              value={server}
              onChange={(e) => setServer(e.target.value)}
              placeholder="nexus.corp.example.com:8443"
              className={`w-full max-w-sm ${input}`}
            />
            <button className={smallButton} disabled={busy || !server.trim()} onClick={look}>
              Show Certificates
            </button>
          </div>
          {offered.map((certificate) => (
            <div key={certificate.fingerprint} className="mt-3 flex items-start justify-between gap-4 text-sm">
              <div>
                <span className="font-medium text-gray-900">{certificate.subjectCn}</span>
                <span className="text-gray-500"> issued by {certificate.issuerCn}</span>
                <code className="block text-xs font-mono text-gray-600 break-all">{certificate.fingerprint}</code>
              </div>
              {certificate.trusted ? (
                <Badge variant="success">Trusted</Badge>
              ) : (
                <button className={smallButton} disabled={busy} onClick={() => add(certificate.pem)}>
                  Trust
                </button>
              )}
            </div>
          ))}
          {offered.length > 0 && (
            <p className="text-xs text-gray-500 mt-2">
              Anybody on the way could have sent these. Compare the fingerprint with one you got from the operator of
              the server. The last one is usually the certificate authority, which stays the same when the server
              gets a new certificate.
            </p>
          )}
        </div>
        <div>
          <label htmlFor="pem" className="block text-sm font-medium text-gray-700 mb-1.5">
            As PEM
          </label>
          <textarea
            id="pem"
            rows={4}
            value={pem}
            onChange={(e) => setPem(e.target.value)}
            placeholder="-----BEGIN CERTIFICATE-----"
            className={`w-full font-mono ${input}`}
          />
          <div className="flex justify-end mt-2">
            <button className={primaryButton} disabled={busy || !pem.trim()} onClick={() => add(pem)}>
              Trust Certificate
            </button>
          </div>
        </div>
      </div>

      <ConfirmDialog
        open={deleting !== null}
        title="Delete Certificate"
        message={`Delete the certificate "${deleting?.subjectCn}"? Connections to servers that need it will fail.`}
        confirmLabel="Delete"
        variant="danger"
        onConfirm={() => {
          const target = deleting;
          setDeleting(null);
          if (target) {
            void run(
              () => api.delete(`/security/ssl/truststore/${target.id}`),
              `Certificate "${target.subjectCn}" deleted`,
              'Failed to delete the certificate',
            );
          }
        }}
        onCancel={() => setDeleting(null)}
      />
    </div>
  );
}
