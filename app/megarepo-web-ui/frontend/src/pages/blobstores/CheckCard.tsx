import type { ReactNode } from 'react';
import { Link } from 'react-router-dom';
import Icon, { type IconName } from '../../components/Icon';
import { Card } from '../../components/Page';
import { formatBytes, formatCount, formatDateTime } from '../../lib/format';
import type { BlobStoreCheck } from '../../types/api';

type Checked = BlobStoreCheck & { report: NonNullable<BlobStoreCheck['report']> };

const isChecked = (check: BlobStoreCheck): check is Checked => !!check.report;

/**
 * Whether files and artifacts match, as the task has found last. What does not match costs space
 * (files nobody uses) or downloads (artifacts without their file), and nothing else shows it.
 */
export default function CheckCard({ checks }: { checks: BlobStoreCheck[] }) {
  const checked = checks.filter(isChecked);
  const orphans = checked.filter((check) => check.report.orphanedBlobs > 0);
  const incomplete = checked.filter((check) => check.report.assetsWithoutContent > 0);
  const foreign = checked.filter((check) => check.report.foreignFiles > 0);
  const files = checked.reduce((sum, check) => sum + check.report.blobs, 0);
  const oldest = checked.map((check) => check.checkedAt ?? '').sort()[0];
  const task = (
    <Link className="font-medium text-blue-700 underline" to="/admin/tasks">
      Check blob stores
    </Link>
  );

  return (
    <Card
      title="Files and artifacts"
      description={checked.length > 0 ? `${formatCount(files, 'file')} checked ${formatDateTime(oldest)}` : undefined}
    >
      {checked.length === 0 ? (
        <p className="text-sm text-gray-800">
          Not compared yet. The task {task} does so every Sunday, and can be started by hand.
        </p>
      ) : (
        <ul className="space-y-3 text-sm text-gray-800">
          {orphans.map(({ blobStore, report }) => (
            <Finding key={`orphans-${blobStore}`} icon="warning" color="text-amber-700">
              <strong className="font-semibold">
                {blobStore}: {formatCount(report.orphanedBlobs, 'file')} ({formatBytes(report.orphanedBytes)}) that no
                artifact uses.
              </strong>{' '}
              {report.orphanedBlobsRemoved
                ? 'They will be deleted after the grace period.'
                : report.removalPreventedBy
                  ? `They are not deleted: ${report.removalPreventedBy}`
                  : 'Earlier versions left them behind. They stay until the setting megarepo.storage.remove-orphaned-files allows the next check to have them deleted. Make a backup before.'}
            </Finding>
          ))}
          {incomplete.map(({ blobStore, report }) => (
            <Finding key={`incomplete-${blobStore}`} icon="error" color="text-red-700">
              <strong className="font-semibold">
                {blobStore}: the file of {formatCount(report.assetsWithoutContent, 'artifact')} is missing.
              </strong>{' '}
              <Link className="font-medium text-blue-700 underline" to="/admin/missing-content">
                Show which
              </Link>
            </Finding>
          ))}
          {foreign.map(({ blobStore, report }) => (
            <Finding key={`foreign-${blobStore}`} icon="info" color="text-blue-700">
              {blobStore}: {formatCount(report.foreignFiles, 'file')} ({formatBytes(report.foreignBytes)}) that MegaRepo
              has not written. It never touches them.
            </Finding>
          ))}
          {orphans.length + incomplete.length === 0 && (
            <Finding icon="success" color="text-emerald-700">
              Every file belongs to an artifact, and every artifact has its file.
            </Finding>
          )}
          {checked.length < checks.length && (
            <li className="text-gray-600">
              Not checked yet:{' '}
              {checks
                .filter((check) => !isChecked(check))
                .map((check) => check.blobStore)
                .join(', ')}
            </li>
          )}
        </ul>
      )}
    </Card>
  );
}

function Finding({ icon, color, children }: { icon: IconName; color: string; children: ReactNode }) {
  return (
    <li className="flex gap-2.5">
      <Icon name={icon} size={18} className={`mt-px shrink-0 ${color}`} />
      <span className="min-w-0 break-words">{children}</span>
    </li>
  );
}
