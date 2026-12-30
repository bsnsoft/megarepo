import { describe, expect, it } from 'vitest';
import { asset, component, group, repository } from '../test/fixtures';
import { assetUrl, componentGuides, installGuides, mavenType, publishGuides, pullCommand, type SetupContext } from './clientSetup';

const HTTPS: SetupContext = {
  origin: 'https://repo.example.com',
  username: 'jane',
  docker: { name: 'docker-all', pullsFrom: ['docker-all', 'docker-hosted'], pushesTo: null },
};
const HTTP: SetupContext = { ...HTTPS, origin: 'http://repo.example.com:8080' };

const code = (guides: ReturnType<typeof installGuides>) =>
  guides.flatMap((guide) => guide.snippets.map((snippet) => snippet.code)).join('\n');

describe('addresses clients are configured with', () => {
  it.each([
    ['maven2', 'https://repo.example.com/repository/all/'],
    ['npm', 'registry=https://repo.example.com/repository/all/'],
    ['pypi', 'index-url = https://repo.example.com/repository/all/simple/'],
    ['nuget', 'https://repo.example.com/repository/all/index.json'],
    ['raw', 'https://repo.example.com/repository/all/PATH/TO/FILE'],
  ])('are complete for %s', (format, expected) => {
    expect(code(installGuides(group('all', format, []), HTTPS))).toContain(expected);
  });

  it('are those for uploads when publishing', () => {
    const publish = (format: string) => code(publishGuides(repository('own', format, 'hosted'), HTTPS));
    // Not the /simple/ directory, which twine cannot upload to.
    expect(publish('pypi')).toContain('--repository-url https://repo.example.com/repository/own/ ');
    expect(publish('npm')).toContain('npm publish --registry=https://repo.example.com/repository/own/');
    expect(publish('nuget')).toContain('add source https://repo.example.com/repository/own/index.json');
    expect(publish('maven2')).toContain('<url>https://repo.example.com/repository/own/</url>');
  });

  /** The tests with the real tools are in test-projects/clients. These were lines that did not work. */
  it('work in a shell, whatever the password is', () => {
    expect(code(installGuides(group('all', 'nuget', []), HTTPS))).toContain("--password 'YOUR_PASSWORD'");
    // The base64 of Linux breaks lines after 76 characters.
    expect(code(installGuides(group('all', 'npm', []), HTTPS))).toContain("| base64 | tr -d '\\n')");
  });

  it('are in the configuration of Yarn 2 and later, which does not read .npmrc', () => {
    const yarn = (guides: ReturnType<typeof installGuides>) => guides.find((guide) => guide.id === 'yarn')?.snippets[0].code;
    expect(yarn(installGuides(group('all', 'npm', []), HTTPS))).toContain(
      'npmRegistryServer: "https://repo.example.com/repository/all/"',
    );
    const publish = yarn(publishGuides(repository('own', 'npm', 'hosted'), HTTP));
    expect(publish).toContain('npmPublishRegistry: "http://repo.example.com:8080/repository/own/"');
    expect(publish).toContain('unsafeHttpWhitelist:\n  - "repo.example.com"');
  });

  it('are not offered for publishing to a proxy or a group', () => {
    expect(publishGuides(repository('central', 'maven2', 'proxy'), HTTPS)).toEqual([]);
    expect(publishGuides(group('all', 'maven2', []), HTTPS)).toEqual([]);
  });
});

describe('using a component', () => {
  it('names the type of a Maven artifact that is no jar', () => {
    const war = component('maven2', 'com.acme|shop|1.0', [
      asset('com/acme/shop/1.0/shop-1.0.war'),
      asset('com/acme/shop/1.0/shop-1.0.war.sha1'),
      asset('com/acme/shop/1.0/shop-1.0.pom'),
    ]);
    expect(mavenType(war)).toBe('war');
    expect(code(componentGuides(war, group('all', 'maven2', []), HTTPS))).toContain('<type>war</type>');
    const jar = component('maven2', 'com.acme|lib|1.0', [asset('lib-1.0.pom'), asset('lib-1.0.jar')]);
    expect(code(componentGuides(jar, group('all', 'maven2', []), HTTPS))).not.toContain('<type>');
    expect(mavenType(component('maven2', 'com.acme|bom|1.0', [asset('bom-1.0.pom')]))).toBe('pom');
  });

  it('takes a scoped npm package from a hosted repository, and its dependencies from elsewhere', () => {
    const scoped = component('npm', '@acme|ui|2.1.0');
    expect(code(componentGuides(scoped, repository('own', 'npm', 'hosted'), HTTPS))).toContain(
      'npm install @acme/ui@2.1.0 --@acme:registry=https://repo.example.com/repository/own/',
    );
    expect(code(componentGuides(scoped, group('all', 'npm', ['own']), HTTPS))).toContain(
      'npm install @acme/ui@2.1.0 --registry=https://repo.example.com/repository/all/',
    );
  });

  it('tells clients to accept plain http where they refuse it', () => {
    const wheel = component('pypi', '|tool|1.0');
    expect(code(componentGuides(wheel, group('all', 'pypi', []), HTTPS))).not.toContain('trusted-host');
    expect(code(componentGuides(wheel, group('all', 'pypi', []), HTTP))).toContain('--trusted-host repo.example.com:8080');
  });

  it('encodes the path of a file, but not its slashes', () => {
    const raw = component('raw', '|notes|', [asset('docs/release notes#1.txt')]);
    expect(code(componentGuides(raw, repository('files', 'raw', 'hosted'), HTTPS))).toBe(
      'curl -fLO https://repo.example.com/repository/files/docs/release%20notes%231.txt',
    );
  });

  it('leaves the path of a file alone that an earlier version has stored encoded', () => {
    expect(assetUrl('https://repo.example.com', 'files', 'a%20b+c.txt')).toBe(
      'https://repo.example.com/repository/files/a%20b%2Bc.txt',
    );
  });

  /** Names and versions come from whoever has uploaded the package. */
  it('does not let a version run commands in the terminal of the reader', () => {
    const hostile = component('pypi', "|tool|1.0; rm -rf ~ #'");
    expect(code(componentGuides(hostile, group('all', 'pypi', []), HTTPS))).toContain(
      `pip install 'tool==1.0; rm -rf ~ #'\\''' --index-url`,
    );
  });
});

describe('Docker', () => {
  const image = component('docker', 'team|app|1.0');

  /** The name of the repository is no part of it: clients reach one repository per host. */
  it('pulls from the host', () => {
    expect(pullCommand(image, repository('docker-hosted', 'docker', 'hosted'), HTTPS)).toBe(
      'docker pull repo.example.com/team/app:1.0',
    );
  });

  it('gives no command for a repository no client can reach, and says what to do', () => {
    const other = repository('team-images', 'docker', 'hosted');
    expect(pullCommand(image, other, HTTPS)).toBeNull();
    const [guide] = componentGuides(image, other, HTTPS);
    expect(guide.snippets).toEqual([]);
    expect(guide.note).toContain('/repository/team-images/v2/');
  });

  it('pulls by digest where there is no tag', () => {
    const untagged = component('docker', '|app|sha256:abc');
    expect(pullCommand(untagged, repository('docker-hosted', 'docker', 'hosted'), HTTPS)).toBe(
      'docker pull repo.example.com/app@sha256:abc',
    );
  });

  it('offers no push where the default repository takes none', () => {
    const [guide] = publishGuides(repository('docker-hosted', 'docker', 'hosted'), HTTPS);
    expect(guide.snippets).toEqual([]);
    const [allowed] = publishGuides(repository('docker-hosted', 'docker', 'hosted'), {
      ...HTTPS,
      docker: { name: 'docker-all', pullsFrom: [], pushesTo: 'docker-hosted' },
    });
    expect(allowed.snippets[1].code).toContain('docker push repo.example.com/IMAGE:TAG');
  });
});
