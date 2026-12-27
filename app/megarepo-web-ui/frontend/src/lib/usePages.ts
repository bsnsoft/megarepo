import { useCallback, useEffect, useRef, useState } from 'react';
import { api } from '../api/client';
import type { PageResponse } from '../types/api';
import { errorMessage } from './format';

export interface Pages<T> {
  /** `null` until the first answer. */
  items: T[] | null;
  total: number | null;
  /** A new list is on its way. What is on screen belongs to the previous question. */
  loading: boolean;
  error: string | null;
  hasMore: boolean;
  loadingMore: boolean;
  /** Why the next page did not come. What is there stays. */
  moreError: string | null;
  loadMore: () => Promise<void>;
  reload: () => Promise<void>;
}

/**
 * A list the server hands out page by page.
 *
 * @param path with its query, without the continuation token. `null` asks for nothing.
 */
export function usePages<T>(path: string | null): Pages<T> {
  const [items, setItems] = useState<T[] | null>(null);
  const [total, setTotal] = useState<number | null>(null);
  const [token, setToken] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [moreError, setMoreError] = useState<string | null>(null);
  const [loading, setLoading] = useState(path !== null);
  const [loadingMore, setLoadingMore] = useState(false);
  const latest = useRef(0);

  const reload = useCallback(async () => {
    const request = ++latest.current;
    setMoreError(null);
    setLoadingMore(false);
    if (path === null) {
      setItems(null);
      setToken(null);
      setTotal(null);
      setError(null);
      setLoading(false);
      return;
    }
    setLoading(true);
    try {
      const page = await api.get<PageResponse<T>>(path);
      if (request !== latest.current) return;
      setItems(page.items);
      setToken(page.continuationToken);
      setTotal(page.total ?? null);
      setError(null);
    } catch (reason) {
      if (request !== latest.current) return;
      // Results of another question would look like the answer to this one.
      setItems(null);
      setToken(null);
      setError(errorMessage(reason, 'The list could not be loaded.'));
    }
    setLoading(false);
  }, [path]);

  useEffect(() => {
    void reload();
    return () => {
      latest.current++;
    };
  }, [reload]);

  async function loadMore() {
    if (path === null || token === null || loadingMore) return;
    const request = latest.current;
    setLoadingMore(true);
    setMoreError(null);
    try {
      const separator = path.includes('?') ? '&' : '?';
      const page = await api.get<PageResponse<T>>(`${path}${separator}continuationToken=${encodeURIComponent(token)}`);
      if (request !== latest.current) return;
      setItems((current) => [...(current ?? []), ...page.items]);
      setToken(page.continuationToken);
      setTotal((current) => page.total ?? current);
    } catch (reason) {
      if (request !== latest.current) return;
      setMoreError(errorMessage(reason, 'The next page could not be loaded.'));
    }
    setLoadingMore(false);
  }

  return { items, total, loading, error, hasMore: token !== null, loadingMore, moreError, loadMore, reload };
}
