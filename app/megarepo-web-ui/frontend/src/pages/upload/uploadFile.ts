import { api } from '../../api/client';

export interface UploadResult {
  repository: string;
  path: string;
  /** Missing if the file belongs to no component, or from an older server. */
  componentId?: string | null;
}

/** `fetch` cannot tell how far an upload is, which matters for files of this size. */
export function uploadFile(
  repository: string,
  fields: FormData,
  onProgress: (percent: number) => void,
): Promise<UploadResult> {
  const token = api.getToken();
  return new Promise((resolve, reject) => {
    const request = new XMLHttpRequest();
    request.open('POST', `/api/v1/components/upload?repository=${encodeURIComponent(repository)}`);
    request.setRequestHeader('X-Requested-With', 'XMLHttpRequest');
    if (token) request.setRequestHeader('Authorization', `Bearer ${token}`);
    request.upload.addEventListener('progress', (event) => {
      if (event.lengthComputable) onProgress(Math.round((event.loaded / event.total) * 100));
    });
    request.addEventListener('load', () => {
      let body: (UploadResult & { message?: string }) | null = null;
      try {
        body = JSON.parse(request.responseText);
      } catch {
        // A proxy in front of the server has answered with a page of its own.
      }
      if (request.status >= 200 && request.status < 300 && body) resolve(body);
      else reject(new Error(body?.message || refusal(request.status)));
    });
    request.addEventListener('error', () =>
      reject(new Error('The connection was lost during the upload. Check your network and try again.')),
    );
    request.send(fields);
  });
}

function refusal(status: number): string {
  switch (status) {
    case 401:
      return 'Your session has expired. Sign in again; what you have entered here stays in another tab.';
    case 403:
      return "You don't have permission to upload to this repository.";
    case 413:
      return 'The file is larger than the server or a proxy in front of it accepts.';
    default:
      return `The upload failed (HTTP ${status}).`;
  }
}

export interface MavenCoordinates {
  artifactId: string;
  version: string;
  classifier: string;
  extension: string;
}

/** What may follow the digits of a version without being a classifier. */
const SUFFIX = '(?:-(?:SNAPSHOT|(?:alpha|beta|rc|cr|m|ga|final|release|jre|android)[.\\d]*|\\d[^-]*))*';
/** The last part that looks like `1.2`, because names can have digits as well: `log4j-1.2-api-2.20.0`. */
const DOTTED = new RegExp(`^(.+)-(\\d+\\.[^-]*${SUFFIX})(?:-(.+))?$`, 'i');
const PLAIN = new RegExp(`^(.+?)-(\\d[^-]*${SUFFIX})(?:-(.+))?$`, 'i');

/** What the name of a Maven file says: `shop-api-1.2.0-sources.jar`. A guess, which can be corrected. */
export function coordinatesOf(fileName: string): MavenCoordinates {
  const extension = /\.tar\.(gz|bz2|xz)$/.exec(fileName)?.[0].slice(1) ?? /\.([^.]+)$/.exec(fileName)?.[1] ?? '';
  const base = extension ? fileName.slice(0, -extension.length - 1) : fileName;
  const match = DOTTED.exec(base) ?? PLAIN.exec(base);
  return match
    ? { artifactId: match[1], version: match[2], classifier: match[3] ?? '', extension }
    : { artifactId: '', version: '', classifier: '', extension };
}
