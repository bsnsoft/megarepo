import type { ReactNode } from 'react';
import type { Pages } from '../lib/usePages';
import type { Component } from '../types/api';
import ComponentTable from './ComponentTable';
import ErrorState from './ErrorState';
import LoadingSpinner from './LoadingSpinner';
import PagedFooter from './PagedFooter';

/** A list of components in all its states. While a new one loads, the old one is dimmed. */
export default function ComponentResults({
  pages,
  repository,
  showRepository,
  empty,
}: {
  pages: Pages<Component>;
  repository?: string;
  showRepository?: boolean;
  empty: ReactNode;
}) {
  if (pages.error) {
    return <ErrorState title="Failed to load components" message={pages.error} onRetry={() => void pages.reload()} />;
  }
  if (!pages.items) {
    return pages.loading ? (
      <div className="py-14">
        <LoadingSpinner message="Loading components" />
      </div>
    ) : null;
  }
  return (
    <div aria-busy={pages.loading} className={pages.loading ? 'opacity-50 transition-opacity' : ''}>
      {pages.items.length === 0 ? (
        empty
      ) : (
        <>
          <ComponentTable components={pages.items} repository={repository} showRepository={showRepository} />
          <PagedFooter pages={pages} noun="components" />
        </>
      )}
    </div>
  );
}
