import { useSearchParams } from 'react-router-dom';
import { api } from '../../api/client';
import Button from '../../components/Button';
import ComponentResults from '../../components/ComponentResults';
import EmptyState from '../../components/EmptyState';
import { Select } from '../../components/Field';
import Page, { Card } from '../../components/Page';
import SearchInput from '../../components/SearchInput';
import { FORMATS, kindOf } from '../../lib/formats';
import { useLoad } from '../../lib/useLoad';
import { usePages } from '../../lib/usePages';
import { useQueryFilter } from '../../lib/useQueryFilter';
import type { Component, Repository } from '../../types/api';

/**
 * One field for all formats: the server splits what is typed into words and looks for each of
 * them in group, name and version, so whole coordinates can be pasted. Everything is part of the
 * address, so a search can be shared and is still there after a look at one of its results.
 */
export default function SearchPage() {
  const [params, setParams] = useSearchParams();
  const [text, setText, query] = useQueryFilter('q');
  const format = params.get('format') ?? '';
  const repository = params.get('repository') ?? '';
  const repositories = useLoad(() => api.get<Repository[]>('/repositories'), []);

  const request = new URLSearchParams(
    Object.entries({ q: query, format, repository }).filter(([, value]) => value !== ''),
  );
  const pages = usePages<Component>(query || format || repository ? `/search?${request}` : null);

  function setFilter(changed: Record<string, string>) {
    setParams(
      (current) => {
        for (const [key, value] of Object.entries(changed)) {
          if (value) current.set(key, value);
          else current.delete(key);
        }
        return current;
      },
      { replace: true },
    );
  }

  const choices = (Array.isArray(repositories.data) ? repositories.data : [])
    .filter((candidate) => !format || candidate.format === format)
    .sort((a, b) => a.name.localeCompare(b.name));

  return (
    <Page title="Search" description="Find components in all repositories by name, group or version.">
      <Card padded={false}>
        <div className="flex flex-wrap gap-2 border-b border-gray-200 px-3 py-2.5">
          <SearchInput
            label="Search components"
            placeholder="e.g. spring-core 6.1, com.acme:shop, @acme/ui"
            className="w-full sm:w-96"
            autoFocus
            value={text}
            onChange={(event) => setText(event.target.value)}
          />
          <Select
            aria-label="Format"
            className="w-auto"
            value={format}
            onChange={(event) => {
              const next = event.target.value;
              const chosen = choices.find((candidate) => candidate.name === repository);
              // A repository of another format would only ever give an empty list.
              setFilter({ format: next, ...(next && chosen && chosen.format !== next ? { repository: '' } : {}) });
            }}
          >
            <option value="">All formats</option>
            {FORMATS.map((candidate) => (
              <option key={candidate.value} value={candidate.value}>
                {candidate.label}
              </option>
            ))}
          </Select>
          <Select
            aria-label="Repository"
            className="w-auto max-w-full"
            value={repository}
            onChange={(event) => setFilter({ repository: event.target.value })}
          >
            <option value="">All repositories</option>
            {repository && !choices.some((candidate) => candidate.name === repository) && (
              <option value={repository}>{repository}</option>
            )}
            {choices.map((candidate) => (
              <option key={candidate.name} value={candidate.name}>
                {candidate.name}
                {kindOf(candidate) === 'group' ? ' (group)' : ''}
              </option>
            ))}
          </Select>
        </div>
        {!query && !format && !repository ? (
          <EmptyState
            title="What are you looking for?"
            description="Words can stand in any order. Coordinates can be pasted as they are, such as com.acme:shop:1.2."
          />
        ) : (
          <ComponentResults
            pages={pages}
            empty={
              <EmptyState
                title="No component found"
                description={
                  <>
                    Only what is stored here is searched. A package that has never been fetched through a proxy does not
                    show up, but can be used all the same.
                  </>
                }
                action={
                  <Button
                    onClick={() => {
                      if (format || repository) setFilter({ format: '', repository: '' });
                      else setText('');
                    }}
                  >
                    {format || repository ? 'Search everywhere' : 'Clear search'}
                  </Button>
                }
              />
            }
          />
        )}
      </Card>
    </Page>
  );
}
