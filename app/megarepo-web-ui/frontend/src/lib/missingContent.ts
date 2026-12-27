import { api } from '../api/client';
import type { MissingBlob, MissingBlobsResponse } from '../types/api';

export interface MissingContentResult {
  missing: MissingBlob[];
  checked: number;
  /** ISO time at which the check was completed. */
  at: string;
}

/**
 * Asks the server for artifacts whose files are gone. It looks for every single file, some
 * hundred per request, which takes a while in a large installation.
 *
 * @param onProgress called after each request with what is known so far
 * @param signal     stops the check between two requests
 */
export async function checkMissingContent(
  onProgress?: (result: Omit<MissingContentResult, 'at'>) => void,
  signal?: AbortSignal,
): Promise<MissingContentResult> {
  const missing: MissingBlob[] = [];
  let checked = 0;
  let token: string | null = null;
  do {
    signal?.throwIfAborted();
    const page: MissingBlobsResponse = await api.get<MissingBlobsResponse>(
      `/admin/missing-blobs${token ? `?continuationToken=${encodeURIComponent(token)}` : ''}`,
    );
    missing.push(...page.items);
    checked += page.checked;
    token = page.continuationToken;
    onProgress?.({ missing: [...missing], checked });
  } while (token);
  const result = { missing, checked, at: new Date().toISOString() };
  remembered = result;
  return result;
}

/** The last complete result in this tab, so that the dashboard does not check again on every visit. */
let remembered: MissingContentResult | null = null;

export function lastMissingContentResult(): MissingContentResult | null {
  return remembered;
}

export function forgetMissingContentResult(): void {
  remembered = null;
}
