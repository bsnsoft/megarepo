import type { ReactNode } from 'react';
import type { Loaded } from '../lib/useLoad';
import ErrorState from './ErrorState';
import LoadingSpinner from './LoadingSpinner';

/** Loading, failed or there: every page that shows data has these three states, and shows them alike. */
export default function Loadable<T>({
  source,
  what,
  children,
}: {
  source: Loaded<T>;
  /** As in "Failed to load {what}". */
  what: string;
  children: (data: T) => ReactNode;
}) {
  if (source.data !== null) {
    return (
      <>
        {source.error && (
          <ErrorState
            title={`Failed to refresh ${what}`}
            message={`${source.error} What you see may be out of date.`}
            onRetry={() => void source.reload()}
          />
        )}
        {children(source.data)}
      </>
    );
  }
  if (source.loading) {
    return (
      <div className="py-16">
        <LoadingSpinner message={`Loading ${what}`} />
      </div>
    );
  }
  return (
    <ErrorState title={`Failed to load ${what}`} message={source.error ?? undefined} onRetry={() => void source.reload()} />
  );
}
