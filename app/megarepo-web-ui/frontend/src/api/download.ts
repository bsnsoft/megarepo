import { api } from './client';

/**
 * Lets the browser download from /repository/ as the logged-in user.
 *
 * A link cannot send the Authorization header the API calls carry, and with anonymous
 * access switched off the server answers a request without it with 401 and the browser's
 * own password dialog. The server accepts the session token as a cookie as well, so it is
 * set right before the browser follows the link, for the repository paths only, and is
 * gone a minute later. Unlike a fetch() into a blob this keeps large artifacts out of
 * memory and leaves progress and resuming to the browser.
 */
export function authorizeDownload(): void {
  const token = api.getToken();
  if (!token) return;
  const secure = window.location.protocol === 'https:' ? '; Secure' : '';
  document.cookie = `access_token=${token}; Path=/repository/; Max-Age=60; SameSite=Strict${secure}`;
}
