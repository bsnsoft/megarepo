import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { AuthProvider } from '../../auth/AuthContext';
import { repository } from '../../test/fixtures';
import { mockFetch, renderPage } from '../../test/harness';
import UploadPage from './UploadPage';
import { coordinatesOf } from './uploadFile';

/** The upload uses XMLHttpRequest for its progress, which `mockFetch` does not see. */
const requests: { url: string; fields: Record<string, FormDataEntryValue> }[] = [];
let answer: (fields: Record<string, FormDataEntryValue>) => { status: number; body: unknown };

class FakeRequest {
  upload = { addEventListener: () => {} };
  status = 0;
  responseText = '';
  private url = '';
  private loaded = () => {};
  open(_method: string, url: string) {
    this.url = url;
  }
  setRequestHeader() {}
  addEventListener(type: string, listener: () => void) {
    if (type === 'load') this.loaded = listener;
  }
  send(data: FormData) {
    const fields = Object.fromEntries(data.entries());
    requests.push({ url: this.url, fields });
    const { status, body } = answer(fields);
    this.status = status;
    this.responseText = JSON.stringify(body);
    queueMicrotask(this.loaded);
  }
}

const REPOSITORIES = [
  repository('central', 'maven2', 'proxy'),
  repository('files', 'raw', 'hosted'),
  repository('maven-releases', 'maven2', 'hosted'),
  repository('npm-hosted', 'npm', 'hosted'),
];

function open(path: string) {
  mockFetch([{ match: '/repositories', body: REPOSITORIES }]);
  renderPage(
    <AuthProvider>
      <UploadPage />
    </AuthProvider>,
    { path },
  );
}

const file = (name: string) => new File(['content'], name);

beforeEach(() => {
  requests.length = 0;
  answer = () => ({ status: 201, body: { repository: 'x', path: 'x', componentId: 'c1' } });
  vi.stubGlobal('XMLHttpRequest', FakeRequest);
  localStorage.clear();
});
afterEach(() => vi.unstubAllGlobals());

describe('upload', () => {
  it('takes the coordinates from the name of the file, and leads to the result', async () => {
    const user = userEvent.setup();
    open('/upload?repository=maven-releases');
    await user.upload(await screen.findByLabelText('Choose files'), [file('shop-api-1.2.0-sources.jar'), file('shop-api-1.2.0.jar')]);
    expect(screen.getByLabelText('Artifact ID')).toHaveValue('shop-api');
    expect(screen.getByLabelText('Version')).toHaveValue('1.2.0');

    await user.click(screen.getByRole('button', { name: 'Upload artifact' }));
    expect(screen.getByLabelText('Group ID')).toHaveAccessibleDescription(/Enter the Group ID/);
    expect(requests).toHaveLength(0);

    await user.type(screen.getByLabelText('Group ID'), 'com.acme');
    await user.click(screen.getByRole('button', { name: 'Upload artifact' }));
    expect(await screen.findByRole('link', { name: 'com.acme:shop-api:1.2.0' })).toHaveAttribute(
      'href',
      '/browse/maven-releases/components/c1',
    );
    expect(requests[0].fields).toMatchObject({ groupId: 'com.acme', 'asset0.classifier': 'sources', 'asset0.extension': 'jar', generatePom: 'true' });
    expect(requests[0].fields).not.toHaveProperty('asset1.classifier');
  });

  it('keeps the file that was refused, with the reason', async () => {
    const user = userEvent.setup();
    answer = (fields) =>
      (fields.file as File).name.startsWith('old')
        ? { status: 400, body: { message: 'old@1.0.0 already exists' } }
        : { status: 201, body: { repository: 'npm-hosted', path: 'x', componentId: null } };
    open('/upload?repository=npm-hosted');
    await user.upload(await screen.findByLabelText('Choose files'), [file('old-1.0.0.tgz'), file('new-1.0.0.tgz')]);
    await user.click(screen.getByRole('button', { name: 'Upload 2 files' }));

    expect(await screen.findByText('old@1.0.0 already exists')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'new-1.0.0.tgz' })).toHaveAttribute('href', '/browse/npm-hosted');
    expect(screen.getByRole('button', { name: 'Remove old-1.0.0.tgz' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Remove new-1.0.0.tgz' })).not.toBeInTheDocument();
  });

  it('puts raw files into a directory', async () => {
    const user = userEvent.setup();
    open('/upload?repository=files');
    await user.type(await screen.findByLabelText(/Directory/), '/tools//1.2/');
    await user.upload(screen.getByLabelText('Choose files'), file('my notes#1.txt'));
    await user.click(screen.getByRole('button', { name: 'Upload file' }));
    await waitFor(() => expect(requests[0]?.fields.path).toBe('tools/1.2/my notes#1.txt'));
  });

  it('refuses a file of the wrong kind before it is uploaded', async () => {
    open('/upload?repository=npm-hosted');
    await userEvent.setup({ applyAccept: false }).upload(await screen.findByLabelText('Choose files'), file('lib.jar'));
    expect(screen.getByRole('alert')).toHaveTextContent('lib.jar is no npm tarball');
  });

  it('says so if the repository of the link takes no uploads', async () => {
    open('/upload?repository=central');
    expect(await screen.findByText(/central takes no uploads/)).toBeInTheDocument();
  });
});

it.each([
  ['shop-api-1.2.0.jar', 'shop-api', '1.2.0', '', 'jar'],
  ['shop-api-1.2.0-sources.jar', 'shop-api', '1.2.0', 'sources', 'jar'],
  ['shop-1.0-SNAPSHOT.war', 'shop', '1.0-SNAPSHOT', '', 'war'],
  ['shop-1.0-SNAPSHOT-tests.jar', 'shop', '1.0-SNAPSHOT', 'tests', 'jar'],
  ['shop-2.0.0-RC1.jar', 'shop', '2.0.0-RC1', '', 'jar'],
  ['guava-33.0.0-jre.jar', 'guava', '33.0.0-jre', '', 'jar'],
  ['dist-1.0-bin.tar.gz', 'dist', '1.0', 'bin', 'tar.gz'],
  ['log4j-1.2-api-2.20.0.jar', 'log4j-1.2-api', '2.20.0', '', 'jar'],
  ['shop-1.0-1.jar', 'shop', '1.0-1', '', 'jar'],
  ['commons-3.jar', 'commons', '3', '', 'jar'],
  ['application.jar', '', '', '', 'jar'],
])('reads %s', (name, artifactId, version, classifier, extension) => {
  expect(coordinatesOf(name)).toEqual({ artifactId, version, classifier, extension });
});
