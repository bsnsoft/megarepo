import { Link } from 'react-router-dom';
import Button from '../../components/Button';
import CopyButton from '../../components/CopyButton';
import DataTable, { type Column } from '../../components/DataTable';
import FormatBadge from '../../components/FormatBadge';
import LoadingSpinner from '../../components/LoadingSpinner';
import Notice from '../../components/Notice';
import Page, { Card } from '../../components/Page';
import { formatBytes, formatCount, formatDateTime } from '../../lib/format';
import { formatLabel } from '../../lib/formats';
import { useMissingContent } from '../../lib/useMissingContent';
import type { MissingBlob } from '../../types/api';
import EmptyComponentsCard from './EmptyComponentsCard';

const COLUMNS: Column<MissingBlob>[] = [
  {
    key: 'path',
    label: 'File',
    sortable: true,
    wrap: true,
    text: (file) => `${file.path} ${file.missingParts.join(' ')}`,
    render: (file) => (
      <>
        <span className="break-all font-mono text-xs text-gray-950">{file.path}</span>
        {file.missingParts.length > 0 && (
          <span className="block text-xs text-gray-600">
            {formatCount(file.missingParts.length, 'layer')} missing:{' '}
            {file.missingParts.map((part) => part.slice(0, 19)).join(', ')}
          </span>
        )}
      </>
    ),
  },
  {
    key: 'repository',
    label: 'Repository',
    sortable: true,
    render: (file) => (
      <Link className="text-blue-700 hover:underline" to={`/admin/repositories/${file.repository}`}>
        {file.repository}
      </Link>
    ),
  },
  {
    key: 'format',
    label: 'Format',
    sortable: true,
    text: (file) => formatLabel(file.format),
    render: (file) => <FormatBadge format={file.format} />,
  },
  {
    key: 'size',
    label: 'Size',
    sortable: true,
    sortType: 'number',
    align: 'right',
    render: (file) => formatBytes(file.size),
  },
  {
    key: 'lastModified',
    label: 'Stored',
    sortable: true,
    sortType: 'date',
    render: (file) => formatDateTime(file.lastModified),
  },
  {
    key: 'blobRef',
    label: 'Blob',
    render: (file) => <CopyButton text={file.blobRef} what={`blob reference of ${file.path}`} />,
  },
];

export default function MissingContentPage() {
  const { result, progress, error, start, stop } = useMissingContent();
  const shown = progress ?? result;
  return (
    <Page
      title="Missing Content"
      description="Files that are in the database, but no longer in their blob store. Clients get an error for them."
      actions={
        progress ? (
          <Button onClick={stop}>Stop check</Button>
        ) : (
          <Button variant="primary" onClick={() => void start()}>
            {result ? 'Check again' : 'Check stored files'}
          </Button>
        )
      }
    >
      <div className="space-y-4">
        {error && (
          <Notice tone="danger" title="The check was not completed">
            {error}
          </Notice>
        )}
        {progress && (
          <Card>
            <div className="flex items-center gap-3 text-sm text-gray-700">
              <LoadingSpinner size={18} message="Checking" />
              {formatCount(progress.checked, 'file')} checked, {progress.missing.length.toLocaleString()} missing. The
              check ends when you leave this page.
            </div>
          </Card>
        )}
        {!progress && !result && !error && (
          <Card>
            <p className="max-w-prose text-sm text-gray-700">
              The check looks for every stored file. That takes a few seconds for some thousand files, and minutes for
              millions or if they are on S3. It changes nothing.
            </p>
          </Card>
        )}
        {!progress && result && result.missing.length === 0 && (
          <Notice tone="success" title="No content is missing">
            {formatCount(result.checked, 'file')} checked on {formatDateTime(result.at)}.
          </Notice>
        )}
        {shown && shown.missing.length > 0 && (
          <>
            <Notice tone="warning" title={`${formatCount(shown.missing.length, 'file')} cannot be delivered`}>
              Restore the blob store from a backup, or publish the artifact again. A proxy fetches
              it again once you have deleted the component here, and Docker images by itself.
              {result && !progress && ` ${formatCount(result.checked, 'file')} checked on ${formatDateTime(result.at)}.`}
            </Notice>
            <Card padded={false}>
              <DataTable
                columns={COLUMNS}
                data={shown.missing}
                keyField="assetId"
                defaultSortKey="path"
                searchPlaceholder="Filter by file or repository"
              />
            </Card>
          </>
        )}
        <EmptyComponentsCard />
      </div>
    </Page>
  );
}
