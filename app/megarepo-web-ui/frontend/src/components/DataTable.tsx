import { useMemo, useState, type MouseEvent, type ReactNode } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import Button from './Button';
import Icon from './Icon';
import SearchInput from './SearchInput';

export type SortType = 'string' | 'number' | 'date';
type SortDir = 'asc' | 'desc';

export interface Column<T> {
  key: string;
  label: string;
  sortable?: boolean;
  sortType?: SortType;
  render?: (row: T) => ReactNode;
  /** What the filter searches. The value under `key` if it is left out, which is right for plain text. */
  text?: (row: T) => string;
  width?: string;
  /** Numbers belong to the right, so that their digits line up. */
  align?: 'left' | 'right';
  /** Long text gives way and wraps; everything else stays on one line. */
  wrap?: boolean;
}

interface DataTableProps<T> {
  columns: Column<T>[];
  data: T[];
  keyField: keyof T;
  onRowClick?: (row: T) => void;
  /** Makes the first column a link, so that rows can be opened with the keyboard and in a new tab. */
  rowHref?: (row: T) => string;
  searchable?: boolean;
  searchPlaceholder?: string;
  /** What to say, and to offer, when there is nothing at all. */
  emptyMessage?: ReactNode;
  /** Further filters, next to the search field. The rows they leave are passed as `data`. */
  filters?: ReactNode;
  /** Set while `filters` hide rows, so an empty table is not taken for an empty list. */
  filtered?: boolean;
  onClearFilters?: () => void;
  actions?: ReactNode;
  pageSize?: number;
  defaultSortKey?: string;
  defaultSortDir?: SortDir;
}

function compareValues(av: unknown, bv: unknown, sortType: SortType): number {
  if (av == null || bv == null) return av == null ? (bv == null ? 0 : 1) : -1;
  if (sortType === 'string' && typeof av !== 'number') {
    return String(av).localeCompare(String(bv), undefined, { numeric: true });
  }
  const toNumber = (value: unknown) =>
    sortType === 'date' && typeof value !== 'number' ? new Date(String(value)).getTime() : Number(value);
  const an = toNumber(av);
  const bn = toNumber(bv);
  if (Number.isNaN(an) || Number.isNaN(bn)) return Number.isNaN(an) ? (Number.isNaN(bn) ? 0 : 1) : -1;
  return an - bn;
}

/** A click on a control in the row, or the end of selecting text, is not a click on the row. */
function isRowClick(event: MouseEvent): boolean {
  return !(event.target as HTMLElement).closest('a, button, input, select, label') && !window.getSelection()?.toString();
}

export default function DataTable<T extends object>({
  columns,
  data,
  keyField,
  onRowClick,
  rowHref,
  searchable = true,
  searchPlaceholder = 'Filter',
  emptyMessage = 'No items found',
  filters,
  filtered: externallyFiltered = false,
  onClearFilters,
  actions,
  pageSize = 50,
  defaultSortKey,
  defaultSortDir = 'asc',
}: DataTableProps<T>) {
  const navigate = useNavigate();
  const [filter, setFilter] = useState('');
  const [sortKey, setSortKey] = useState<string | null>(defaultSortKey ?? null);
  const [sortDir, setSortDir] = useState<SortDir>(defaultSortDir);
  const [requestedPage, setPage] = useState(0);

  const matching = useMemo(() => {
    const words = filter.toLowerCase().split(/\s+/).filter(Boolean);
    if (words.length === 0) return data;
    return data.filter((row) => {
      const text = columns
        .map((column) => (column.text ? column.text(row) : ((row as Record<string, unknown>)[column.key] ?? '')))
        .join('\n')
        .toLowerCase();
      return words.every((word) => text.includes(word));
    });
  }, [data, filter, columns]);

  const sorted = useMemo(() => {
    if (!sortKey) return matching;
    const sortType = columns.find((column) => column.key === sortKey)?.sortType ?? 'string';
    return [...matching].sort((a, b) => {
      const order = compareValues(
        (a as Record<string, unknown>)[sortKey],
        (b as Record<string, unknown>)[sortKey],
        sortType,
      );
      return sortDir === 'asc' ? order : -order;
    });
  }, [matching, sortKey, sortDir, columns]);

  const totalPages = Math.max(1, Math.ceil(sorted.length / pageSize));
  // Deleting the last row of the last page must not leave an empty page behind.
  const page = Math.min(requestedPage, totalPages - 1);
  const paged = sorted.slice(page * pageSize, (page + 1) * pageSize);

  function handleSort(key: string) {
    if (sortKey === key) {
      setSortDir((dir) => (dir === 'asc' ? 'desc' : 'asc'));
    } else {
      setSortKey(key);
      setSortDir('asc');
    }
  }

  function clearFilters() {
    setFilter('');
    onClearFilters?.();
  }

  const isFiltered = filter.trim() !== '' || externallyFiltered;

  return (
    <div className="w-full">
      {(searchable || filters || actions) && (
        <div className="flex flex-wrap items-center gap-2 border-b border-gray-200 px-3 py-2.5">
          {searchable && (
            <SearchInput
              label={searchPlaceholder.replace(/\.\.\.$/, '')}
              value={filter}
              className="w-full sm:w-72"
              onChange={(event) => {
                setFilter(event.target.value);
                setPage(0);
              }}
            />
          )}
          {filters}
          {isFiltered && data.length > 0 && (
            <span role="status" className="text-xs text-gray-500">
              {matching.length.toLocaleString()} {matching.length === 1 ? 'match' : 'matches'}
            </span>
          )}
          {actions && <div className="ml-auto flex flex-wrap gap-2">{actions}</div>}
        </div>
      )}

      <div className="relative overflow-x-auto">
        <table className="w-full">
          <thead>
            <tr>
              {columns.map((column) => {
                const active = sortKey === column.key;
                const right = column.align === 'right';
                return (
                  <th
                    key={column.key}
                    scope="col"
                    style={column.width ? { width: column.width } : undefined}
                    aria-sort={active ? (sortDir === 'asc' ? 'ascending' : 'descending') : undefined}
                    className={`whitespace-nowrap border-b border-gray-200 bg-gray-50 px-3 py-2 text-xs font-semibold text-gray-600 ${right ? 'text-right' : 'text-left'}`}
                  >
                    {column.sortable ? (
                      <button
                        type="button"
                        onClick={() => handleSort(column.key)}
                        className={`group inline-flex items-center gap-1 uppercase tracking-wider hover:text-gray-900 ${right ? 'flex-row-reverse' : ''}`}
                      >
                        {column.label}
                        <Icon
                          name={active && sortDir === 'desc' ? 'arrowDown' : 'arrowUp'}
                          size={12}
                          className={active ? 'text-gray-800' : 'opacity-0 group-hover:opacity-60 group-focus-visible:opacity-60'}
                        />
                      </button>
                    ) : (
                      column.label || <span className="sr-only">Actions</span>
                    )}
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {paged.length === 0 ? (
              <tr>
                <td colSpan={columns.length} className="px-4 py-10 text-center text-sm text-gray-600">
                  {isFiltered ? (
                    <div className="space-y-3">
                      <p>Nothing matches the filter.</p>
                      <Button size="sm" onClick={clearFilters}>
                        Clear filter
                      </Button>
                    </div>
                  ) : (
                    emptyMessage
                  )}
                </td>
              </tr>
            ) : (
              paged.map((row) => {
                const href = rowHref?.(row);
                const open = onRowClick ? () => onRowClick(row) : href ? () => navigate(href) : undefined;
                return (
                  <tr
                    key={String(row[keyField])}
                    className={`border-b border-gray-100 last:border-b-0 ${open ? 'cursor-pointer' : ''}`}
                    onClick={open && ((event) => isRowClick(event) && open())}
                  >
                    {columns.map((column, index) => {
                      const content = column.render
                        ? column.render(row)
                        : String((row as Record<string, unknown>)[column.key] ?? '');
                      return (
                        <td
                          key={column.key}
                          className={`px-3 py-2 align-middle text-sm text-gray-700 ${column.wrap ? 'break-words' : 'whitespace-nowrap'} ${column.align === 'right' ? 'text-right tabular-nums' : ''}`}
                        >
                          {href && index === 0 ? (
                            <Link to={href} className="font-medium text-gray-950 hover:text-blue-700 hover:underline">
                              {content}
                            </Link>
                          ) : (
                            content
                          )}
                        </td>
                      );
                    })}
                  </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>

      {totalPages > 1 && (
        <nav aria-label="Pages" className="flex flex-wrap items-center justify-between gap-2 border-t border-gray-200 px-3 py-2">
          <span className="text-xs text-gray-600">
            {page * pageSize + 1}–{Math.min((page + 1) * pageSize, sorted.length)} of {sorted.length.toLocaleString()}
          </span>
          <div className="flex gap-1.5">
            <Button size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>
              Previous
            </Button>
            <Button size="sm" disabled={page >= totalPages - 1} onClick={() => setPage(page + 1)}>
              Next
            </Button>
          </div>
        </nav>
      )}
    </div>
  );
}
