import { useEffect, useState } from 'react';
import { api } from '../../../api/client';
import type { Repository } from '../../../types/api';
import {
  ACTIONS,
  formatPrivileges,
  parsePrivileges,
  scopeKey,
  type Action,
  type Grant,
  type ParsedPrivileges,
} from './privileges';

interface Props {
  /** Privilege names, as the role stores them. Read once; later changes come from here. */
  initial: string[];
  onChange: (privileges: string[]) => void;
}

const COLUMN_LABELS: Record<Action, string> = {
  browse: 'Browse',
  read: 'Read',
  add: 'Add',
  edit: 'Edit',
  delete: 'Delete',
};

const FORMAT_LABELS: Record<string, string> = {
  maven2: 'Maven',
  npm: 'npm',
  pypi: 'PyPI',
  nuget: 'NuGet',
  docker: 'Docker',
  raw: 'raw',
};

function formatLabel(format: string): string {
  return FORMAT_LABELS[format] ?? format;
}

function scopeLabel({ format, repository }: { format: string; repository: string }): string {
  if (repository !== '*') {
    return repository;
  }
  return format === '*' ? 'All repositories' : `All ${formatLabel(format)} repositories`;
}

/** Which repositories a role may use, and for what. */
export default function PrivilegeEditor({ initial, onChange }: Props) {
  const [value, setValue] = useState<ParsedPrivileges>(() => parsePrivileges(initial));
  const [repositories, setRepositories] = useState<Repository[]>([]);

  useEffect(() => {
    // Without the list, privileges for all repositories and by name still work.
    api
      .get<Repository[]>('/repositories')
      .then(setRepositories)
      .catch(() => setRepositories([]));
  }, []);

  function update(next: ParsedPrivileges) {
    setValue(next);
    onChange(formatPrivileges(next));
  }

  function updateGrant(index: number, change: Partial<Grant>) {
    update({
      ...value,
      grants: value.grants.map((grant, i) => (i === index ? { ...grant, ...change } : grant)),
    });
  }

  function toggleAction(index: number, action: Action) {
    const { actions } = value.grants[index];
    updateGrant(index, {
      actions: ACTIONS.filter((a) => (a === action ? !actions.includes(a) : actions.includes(a))),
    });
  }

  function addGrant(key: string) {
    const separator = key.indexOf('/');
    const scope = { format: key.slice(0, separator), repository: key.slice(separator + 1) };
    update({ ...value, grants: [...value.grants, { ...scope, actions: ['browse', 'read'], settings: false }] });
  }

  function updateOther(index: number, name: string) {
    update({ ...value, others: value.others.map((other, i) => (i === index ? name : other)) });
  }

  const used = new Set(value.grants.map(scopeKey));
  const formats = [...new Set(repositories.map((repo) => repo.format))].sort();
  const groups = [
    { label: 'Several repositories', scopes: ['*', ...formats].map((format) => ({ format, repository: '*' })) },
    ...formats.map((format) => ({
      label: formatLabel(format),
      scopes: repositories
        .filter((repo) => repo.format === format)
        .map((repo) => ({ format, repository: repo.name }))
        .sort((a, b) => a.repository.localeCompare(b.repository)),
    })),
  ].map((group) => ({ ...group, scopes: group.scopes.filter((scope) => !used.has(scopeKey(scope))) }));

  return (
    <div>
      <h4 className="block text-sm font-medium text-gray-700 mb-1.5">Permissions</h4>

      {value.grants.length > 0 && (
        <table className="w-full text-sm mb-2">
          <thead>
            <tr className="text-xs font-medium text-gray-600 border-b border-gray-200">
              <th scope="col" className="text-left font-medium py-1.5 pr-2">
                Repository
              </th>
              {ACTIONS.map((action) => (
                <th key={action} scope="col" className="font-medium py-1.5 px-1 w-14 text-center">
                  {COLUMN_LABELS[action]}
                </th>
              ))}
              <th scope="col" className="font-medium py-1.5 px-1 w-16 text-center">
                Settings
              </th>
              <th scope="col" className="w-16">
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {value.grants.map((grant, index) => {
              const label = scopeLabel(grant);
              return (
                <tr key={scopeKey(grant)} className="border-b border-gray-100">
                  <td className="text-gray-900 py-1.5 pr-2 break-all">{label}</td>
                  {ACTIONS.map((action) => (
                    <td key={action} className="text-center px-1">
                      <input
                        type="checkbox"
                        aria-label={`${COLUMN_LABELS[action]} ${label}`}
                        checked={grant.actions.includes(action)}
                        onChange={() => toggleAction(index, action)}
                        className="w-4 h-4 rounded border-gray-300 text-blue-600 focus:ring-blue-600"
                      />
                    </td>
                  ))}
                  <td className="text-center px-1">
                    <input
                      type="checkbox"
                      aria-label={`Settings ${label}`}
                      checked={grant.settings}
                      onChange={() => updateGrant(index, { settings: !grant.settings })}
                      className="w-4 h-4 rounded border-gray-300 text-blue-600 focus:ring-blue-600"
                    />
                  </td>
                  <td className="text-right">
                    <button
                      type="button"
                      aria-label={`Remove ${label}`}
                      onClick={() => update({ ...value, grants: value.grants.filter((_, i) => i !== index) })}
                      className="px-1.5 py-1 text-xs font-medium text-gray-600 hover:text-red-600 rounded-md transition-colors"
                    >
                      Remove
                    </button>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}

      {value.others.map((name, index) => (
        <div key={index} className="flex gap-2 mb-2">
          <input
            type="text"
            aria-label="Privilege by name"
            value={name}
            onChange={(e) => updateOther(index, e.target.value)}
            placeholder="e.g. nx-repository-view-npm-packages-read"
            className="flex-1 px-3 py-2 border border-gray-300 rounded-md text-sm text-gray-700 bg-white placeholder:text-gray-500 focus:outline-none focus:border-blue-600 focus:ring-1 focus:ring-blue-600 transition-colors font-mono"
          />
          <button
            type="button"
            aria-label={`Remove ${name || 'privilege'}`}
            onClick={() => update({ ...value, others: value.others.filter((_, i) => i !== index) })}
            className="px-1.5 py-1 text-xs font-medium text-gray-600 hover:text-red-600 rounded-md transition-colors"
          >
            Remove
          </button>
        </div>
      ))}

      <div className="flex flex-wrap items-center gap-2">
        <select
          aria-label="Add permissions for a repository"
          value=""
          onChange={(e) => addGrant(e.target.value)}
          className="px-3 py-2 border border-gray-300 rounded-md text-sm text-gray-700 bg-white focus:outline-none focus:border-blue-600 focus:ring-1 focus:ring-blue-600 transition-colors"
        >
          <option value="" disabled>
            Add permissions for…
          </option>
          {groups
            .filter((group) => group.scopes.length > 0)
            .map((group) => (
              <optgroup key={group.label} label={group.label}>
                {group.scopes.map((scope) => (
                  <option key={scopeKey(scope)} value={scopeKey(scope)}>
                    {scopeLabel(scope)}
                  </option>
                ))}
              </optgroup>
            ))}
        </select>
        <button
          type="button"
          onClick={() => update({ ...value, others: [...value.others, ''] })}
          className="px-3 py-2 text-sm font-medium text-blue-700 hover:bg-blue-50 rounded-md transition-colors"
        >
          Add privilege by name
        </button>
      </div>

      <p className="text-xs text-gray-600 mt-2">
        Browse: see and search. Read: download. Add: publish. Edit: replace what is published. Delete: remove it.
        Settings: change or delete the repository itself. Publishing usually needs Read, Add and Edit.
      </p>
    </div>
  );
}
