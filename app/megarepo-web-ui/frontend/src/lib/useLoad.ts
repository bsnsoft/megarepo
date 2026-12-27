import { useCallback, useEffect, useRef, useState } from 'react';
import { errorMessage } from './format';

export interface Loaded<T> {
  data: T | null;
  /** True until the first answer, not while reloading: what is on screen stays there. */
  loading: boolean;
  error: string | null;
  reload: () => Promise<void>;
  setData: (data: T) => void;
}

/**
 * Loads data when the component appears and whenever `deps` change. An answer to a question
 * that is no longer asked is dropped, so a slow request cannot replace the result of a later one.
 */
export function useLoad<T>(load: () => Promise<T>, deps: readonly unknown[] = []): Loaded<T> {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const latest = useRef(0);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const current = useCallback(load, deps);

  const reload = useCallback(async () => {
    const request = ++latest.current;
    try {
      const result = await current();
      if (request !== latest.current) return;
      setData(result);
      setError(null);
    } catch (reason) {
      if (request !== latest.current) return;
      setError(errorMessage(reason, 'The data could not be loaded.'));
    }
    setLoading(false);
  }, [current]);

  useEffect(() => {
    void reload();
    return () => {
      latest.current++;
    };
  }, [reload]);

  return { data, loading, error, reload, setData };
}
