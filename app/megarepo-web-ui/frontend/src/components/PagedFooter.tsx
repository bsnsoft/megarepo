import type { Pages } from '../lib/usePages';
import Button from './Button';

/** Below a list that comes in pages: how much of it is there, and the rest of it. */
export default function PagedFooter({ pages, noun }: { pages: Pages<unknown>; noun: string }) {
  if (!pages.items || pages.items.length === 0) return null;
  const shown = pages.items.length.toLocaleString();
  return (
    <div className="flex flex-wrap items-center gap-3 border-t border-gray-200 px-3 py-2 text-xs text-gray-600">
      <span role="status">
        {pages.total !== null && pages.total > pages.items.length
          ? `${shown} of ${pages.total.toLocaleString()} ${noun}`
          : pages.hasMore
            ? `The first ${shown} ${noun}`
            : `All ${shown} ${noun}`}
      </span>
      {pages.hasMore && (
        <Button size="sm" busy={pages.loadingMore} onClick={() => void pages.loadMore()}>
          {pages.loadingMore ? 'Loading' : 'Load more'}
        </Button>
      )}
      {pages.moreError && (
        <span role="alert" className="text-red-700">
          {pages.moreError}
        </span>
      )}
    </div>
  );
}
