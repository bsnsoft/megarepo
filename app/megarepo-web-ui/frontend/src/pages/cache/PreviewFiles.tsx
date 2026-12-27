import { formatBytes, formatDateTime } from '../../lib/format';
import type { CleanupPreviewResponse } from '../../types/api';

/** The files a policy would delete, or the first of them. */
export default function PreviewFiles({ result }: { result: CleanupPreviewResponse }) {
  return (
    <>
      {result.assetsToDelete.length < result.count && (
        <p className="mb-2 text-xs text-gray-600">
          The first {result.assetsToDelete.length.toLocaleString()} of them:
        </p>
      )}
      <div className="max-h-80 overflow-auto rounded-md border border-gray-200">
        <table className="w-full text-xs">
          <thead>
            <tr className="text-left text-gray-600">
              <th scope="col" className="sticky top-0 bg-gray-50 px-3 py-2 font-semibold">
                File
              </th>
              <th scope="col" className="sticky top-0 bg-gray-50 px-3 py-2 text-right font-semibold">
                Size
              </th>
              <th scope="col" className="sticky top-0 bg-gray-50 px-3 py-2 font-semibold">
                Updated
              </th>
            </tr>
          </thead>
          <tbody>
            {result.assetsToDelete.map((asset) => (
              <tr key={asset.id} className="border-t border-gray-100">
                <td className="break-all px-3 py-1.5 font-mono text-gray-800">{asset.path}</td>
                <td className="whitespace-nowrap px-3 py-1.5 text-right tabular-nums text-gray-700">
                  {formatBytes(asset.fileSize)}
                </td>
                <td className="whitespace-nowrap px-3 py-1.5 text-gray-700">{formatDateTime(asset.lastModified)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}
