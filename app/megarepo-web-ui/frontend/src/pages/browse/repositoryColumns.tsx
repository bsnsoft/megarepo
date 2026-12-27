import type { Column } from '../../components/DataTable';
import FormatBadge from '../../components/FormatBadge';
import TypeBadge from '../../components/TypeBadge';
import { formatBytes, formatCount } from '../../lib/format';
import { formatLabel, kindOf, membersOf } from '../../lib/formats';
import type { Repository } from '../../types/api';

/** Repositories as a way to their content. How they are set up is on the page under Administration. */
export const REPOSITORY_COLUMNS: Column<Repository>[] = [
  { key: 'name', label: 'Repository', sortable: true },
  {
    key: 'format',
    label: 'Format',
    sortable: true,
    text: (repository) => formatLabel(repository.format),
    render: (repository) => <FormatBadge format={repository.format} />,
  },
  { key: 'type', label: 'Type', sortable: true, render: (repository) => <TypeBadge type={repository.type} /> },
  {
    key: 'content',
    label: 'Content',
    wrap: true,
    text: (repository) => (repository.online ? '' : 'offline'),
    render: (repository) => (
      <span className="text-gray-600">
        {!repository.online && <strong className="font-semibold text-gray-800">Offline. </strong>}
        {kindOf(repository) === 'group'
          ? membersOf(repository).join(', ') || 'No members'
          : [formatCount(repository.componentCount, 'component'), formatBytes(repository.totalSize)].map((part, index) => (
              <span key={part} className="whitespace-nowrap">
                {index > 0 && ', '}
                {part}
              </span>
            ))}
      </span>
    ),
  },
];
