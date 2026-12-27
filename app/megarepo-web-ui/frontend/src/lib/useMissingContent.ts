import { useCallback, useEffect, useRef, useState } from 'react';
import { errorMessage } from './format';
import { checkMissingContent, lastMissingContentResult, type MissingContentResult } from './missingContent';

export interface MissingContentCheck {
  /** The last complete check in this tab. */
  result: MissingContentResult | null;
  /** While a check runs, what it has found so far. */
  progress: Omit<MissingContentResult, 'at'> | null;
  error: string | null;
  start: () => Promise<void>;
  stop: () => void;
}

export function useMissingContent(): MissingContentCheck {
  const [result, setResult] = useState(lastMissingContentResult);
  const [progress, setProgress] = useState<MissingContentCheck['progress']>(null);
  const [error, setError] = useState<string | null>(null);
  const controller = useRef<AbortController | null>(null);

  const stop = useCallback(() => {
    controller.current?.abort();
    controller.current = null;
    setProgress(null);
  }, []);

  const start = useCallback(async () => {
    controller.current?.abort();
    const own = new AbortController();
    controller.current = own;
    setError(null);
    setProgress({ missing: [], checked: 0 });
    try {
      const done = await checkMissingContent((soFar) => !own.signal.aborted && setProgress(soFar), own.signal);
      if (own.signal.aborted) return;
      setResult(done);
    } catch (reason) {
      if (own.signal.aborted) return;
      setError(errorMessage(reason, 'The check could not be completed.'));
    }
    setProgress(null);
  }, []);

  // Leaving the page ends the check. It asks the disk for every file, which nobody waits for any more.
  useEffect(() => () => controller.current?.abort(), []);

  return { result, progress, error, start, stop };
}
