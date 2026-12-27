import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useDebounced } from './useDebounced';

/**
 * A text filter that lives in the address. Coming back from a result shows the same list again,
 * a link leads to it, and the back button does not go through every letter.
 *
 * @returns what is in the field, how to change it, and the text to search for
 */
export function useQueryFilter(key: string): [string, (value: string) => void, string] {
  const [params, setParams] = useSearchParams();
  const inAddress = params.get(key) ?? '';
  const [text, setText] = useState(inAddress);
  const settled = useDebounced(text);
  const written = useRef(inAddress);

  // Somebody else has changed the address: the search field at the top, or the back button.
  useEffect(() => {
    if (inAddress !== written.current) {
      written.current = inAddress;
      setText(inAddress);
    }
  }, [inAddress]);

  useEffect(() => {
    if (settled !== text || settled.trim() === written.current) return;
    written.current = settled.trim();
    setParams(
      (current) => {
        if (written.current) current.set(key, written.current);
        else current.delete(key);
        return current;
      },
      { replace: true },
    );
  }, [settled, text, key, setParams]);

  return [text, setText, inAddress];
}
