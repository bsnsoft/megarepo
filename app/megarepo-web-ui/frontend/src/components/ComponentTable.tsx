import { Link, useNavigate } from 'react-router-dom';
import { componentName, componentVersion } from '../lib/formats';
import { formatBytes, formatDateTime, formatRelative } from '../lib/format';
import type { Component } from '../types/api';
import FormatBadge from './FormatBadge';

export function componentPath(component: Component, repository = component.repository): string {
  return `/browse/${encodeURIComponent(repository)}/components/${component.id}`;
}

const HEADER = 'whitespace-nowrap border-b border-gray-200 bg-gray-50 px-3 py-2 text-left text-xs font-semibold text-gray-600';

/**
 * Components as the server has sorted them: by name, the newest version first.
 *
 * @param repository the repository somebody is in. Without it, format and repository are shown.
 */
export default function ComponentTable({
  components,
  repository,
  showRepository = !repository,
}: {
  components: Component[];
  repository?: string;
  showRepository?: boolean;
}) {
  const navigate = useNavigate();
  return (
    <div className="relative overflow-x-auto">
      <table className="w-full text-sm">
        <thead>
          <tr>
            <th scope="col" className={HEADER}>
              Component
            </th>
            <th scope="col" className={HEADER}>
              Version
            </th>
            {!repository && (
              <th scope="col" className={HEADER}>
                Format
              </th>
            )}
            {showRepository && (
              <th scope="col" className={HEADER}>
                Repository
              </th>
            )}
            <th scope="col" className={`${HEADER} text-right`}>
              Files
            </th>
            <th scope="col" className={`${HEADER} text-right`}>
              Size
            </th>
            <th scope="col" className={HEADER}>
              Updated
            </th>
          </tr>
        </thead>
        <tbody>
          {components.map((component) => {
            const path = componentPath(component, repository);
            const updated = component.assets.reduce<string | null>(
              (latest, asset) => (!latest || asset.lastModified > latest ? asset.lastModified : latest),
              null,
            );
            const isDocker = component.format === 'docker';
            return (
              <tr
                key={component.id}
                className="cursor-pointer border-b border-gray-100 last:border-b-0"
                onClick={(event) => {
                  if (!(event.target as HTMLElement).closest('a, button') && !window.getSelection()?.toString()) {
                    navigate(path);
                  }
                }}
              >
                <td className="min-w-48 px-3 py-2">
                  <Link to={path} className="break-words font-medium text-gray-950 hover:text-blue-700 hover:underline">
                    {componentName(component)}
                  </Link>
                </td>
                <td className="px-3 py-2">
                  <span
                    className="inline-block max-w-56 truncate align-bottom font-mono text-xs text-gray-800"
                    title={componentVersion(component)}
                  >
                    {componentVersion(component) || '–'}
                  </span>
                </td>
                {!repository && (
                  <td className="px-3 py-2">
                    <FormatBadge format={component.format} />
                  </td>
                )}
                {showRepository && <td className="px-3 py-2 text-gray-700">{component.repository}</td>}
                {/* Counting the layers would mean reading every manifest. The page of the image does. */}
                <td className="px-3 py-2 text-right tabular-nums text-gray-700">
                  {isDocker ? '–' : component.assets.length}
                </td>
                <td className="whitespace-nowrap px-3 py-2 text-right tabular-nums text-gray-700">
                  {isDocker ? '–' : formatBytes(component.assets.reduce((sum, asset) => sum + asset.fileSize, 0))}
                </td>
                <td className="whitespace-nowrap px-3 py-2 text-gray-600" title={formatDateTime(updated)}>
                  {formatRelative(updated)}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
