import type { Asset, Component, Repository } from '../types/api';
import { fileName } from './format';
import { kindOf } from './formats';

/**
 * What to put into which file, or to type, to use a repository with the tools of its format.
 *
 * Everything here is meant to be pasted as it is: complete addresses, the user name of whoever
 * is looking, and `YOUR_PASSWORD` as the one thing to fill in.
 */

export interface Snippet {
  title: string;
  code: string;
}

export interface Guide {
  id: string;
  label: string;
  snippets: Snippet[];
  note?: string;
}

export interface SetupContext {
  /** Scheme, host and port under which this page was opened: the address that works from here. */
  origin: string;
  username: string;
  /** What Docker clients reach under `/v2/`; `null` while it is not known. */
  docker: DockerRegistry | null;
}

export interface DockerRegistry {
  /** The repository behind `/v2/`. */
  name: string;
  /** The repositories whose images can be pulled there: itself and, for a group, its members. */
  pullsFrom: string[];
  /** The repository that takes what is pushed there, if any does. */
  pushesTo: string | null;
}

const PASSWORD = 'YOUR_PASSWORD';

export function repositoryUrl(origin: string, name: string): string {
  return `${origin}/repository/${encodeURIComponent(name)}/`;
}

/** The address a client is configured with. For NuGet that is a file, for pip a directory below. */
export function clientUrl(origin: string, repository: Pick<Repository, 'name' | 'format'>): string {
  const url = repositoryUrl(origin, repository.name);
  if (repository.format === 'nuget') return `${url}index.json`;
  if (repository.format === 'pypi') return `${url}simple/`;
  if (repository.format === 'docker') return new URL(origin).host;
  return url;
}

/** Plain http to another machine. Most clients refuse that until they are told otherwise. */
function isInsecure(origin: string): boolean {
  const { protocol, hostname } = new URL(origin);
  return protocol === 'http:' && hostname !== 'localhost' && !hostname.startsWith('127.');
}

/**
 * Quotes a value for the shell where it needs it. Names and versions come from whoever has
 * uploaded the component, and end up in the terminal of whoever copies the line.
 */
function sh(value: string): string {
  return /^[\w@%+=:,./~-]+$/.test(value) ? value : `'${value.replace(/'/g, `'\\''`)}'`;
}

function xml(value: string): string {
  return value.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

// ── Setting up a client ──────────────────────────────────────────────────

/** How to install from this repository. */
export function installGuides(repository: Repository, context: SetupContext): Guide[] {
  const url = clientUrl(context.origin, repository);
  const insecure = isInsecure(context.origin);
  const { host } = new URL(context.origin);
  switch (repository.format) {
    case 'maven2':
      return [
        {
          id: 'maven',
          label: 'Maven',
          // Everything is asked of a mirror, and a hosted repository has only what is its own.
          snippets:
            kindOf(repository) === 'hosted'
              ? [mavenRepository(repository, context), mavenLogin(repository, context)]
              : [mavenSettings(repository, context), MAVEN_SNAPSHOTS],
          note: kindOf(repository) === 'hosted' && insecure ? INSECURE_MAVEN : undefined,
        },
        { id: 'gradle', label: 'Gradle', snippets: [gradleRepository(repository, context)] },
      ];
    case 'npm':
      return [
        {
          id: 'npm',
          label: 'npm, pnpm, Yarn 1',
          snippets: [
            { title: '.npmrc', code: `registry=${url}` },
            { title: 'Log in, if anonymous access is off', code: npmLogin(url, context) },
          ],
          note: insecure ? INSECURE_PNPM : undefined,
        },
        {
          id: 'yarn',
          label: 'Yarn 2+',
          snippets: [yarnConfiguration('npmRegistryServer', url, context, 'Only needed if anonymous access is off')],
          note: YARN_AGE_GATE,
        },
      ];
    case 'pypi':
      return [
        {
          id: 'pip',
          label: 'pip',
          snippets: [
            {
              title: 'pip.conf (pip.ini on Windows)',
              code: ['[global]', `index-url = ${url}`, ...(insecure ? [`trusted-host = ${host}`] : [])].join('\n'),
            },
          ],
          note: `If anonymous access is off, put the login into the address: ${url.replace('://', `://${context.username}:${PASSWORD}@`)}`,
        },
      ];
    case 'nuget':
      return [
        {
          id: 'nuget',
          label: '.NET',
          snippets: [{ title: 'Terminal', code: nugetSource(repository, context) }],
        },
      ];
    case 'docker':
      return [dockerGuide(repository, context, `docker pull ${host}/IMAGE:TAG`)];
    default:
      return [
        {
          id: 'curl',
          label: 'curl',
          snippets: [{ title: 'Terminal', code: `curl -fLO ${url}PATH/TO/FILE` }],
          note: `If anonymous access is off, add -u ${sh(context.username)}.`,
        },
      ];
  }
}

/** How to publish to this repository. Empty for proxies and groups, which take no uploads. */
export function publishGuides(repository: Repository, context: SetupContext): Guide[] {
  if (kindOf(repository) !== 'hosted') return [];
  const url = clientUrl(context.origin, repository);
  const base = repositoryUrl(context.origin, repository.name);
  const { host } = new URL(context.origin);
  switch (repository.format) {
    case 'maven2':
      return [
        {
          id: 'maven',
          label: 'Maven',
          snippets: [
            {
              title: 'pom.xml, then run: mvn deploy',
              code: `<distributionManagement>
  <repository>
    <id>${xml(repository.name)}</id>
    <url>${xml(url)}</url>
  </repository>
</distributionManagement>`,
            },
            {
              ...mavenLogin(repository, context),
              title: '~/.m2/settings.xml',
            },
          ],
        },
        {
          id: 'gradle',
          label: 'Gradle',
          snippets: [
            {
              title: 'build.gradle.kts, then run: ./gradlew publish',
              code: `publishing {
    repositories {
        maven {
            url = uri("${url}")${insecureGradle(context.origin, 12)}
            credentials {
                username = "${context.username}"
                password = providers.gradleProperty("megarepoPassword").get()
            }
        }
    }
}`,
            },
          ],
          note: 'Needs the plugin maven-publish, and megarepoPassword in ~/.gradle/gradle.properties.',
        },
      ];
    case 'npm':
      return [
        {
          id: 'npm',
          label: 'npm',
          snippets: [
            { title: 'Log in once', code: npmLogin(url, context) },
            { title: 'In the directory of the package', code: `npm publish --registry=${url}` },
          ],
        },
        {
          id: 'yarn',
          label: 'Yarn 2+',
          snippets: [
            yarnConfiguration('npmPublishRegistry', url, context),
            { title: 'In the directory of the package', code: 'yarn npm publish' },
          ],
        },
      ];
    case 'pypi':
      return [
        {
          id: 'twine',
          label: 'twine',
          snippets: [{ title: 'Terminal', code: `twine upload --repository-url ${base} -u ${sh(context.username)} dist/*` }],
        },
      ];
    case 'nuget':
      return [
        {
          id: 'nuget',
          label: '.NET',
          // An API key alone is not enough: the client sends it with the package, but it needs the
          // index of the repository first, and asks for that without the key.
          snippets: [
            { title: 'Once per machine', code: nugetSource(repository, context) },
            { title: 'Terminal', code: `dotnet nuget push MyPackage.1.0.0.nupkg --source ${repository.name}` },
          ],
          note: 'NuGet warns that there is no API key. The login is enough.',
        },
      ];
    case 'docker':
      return [dockerGuide(repository, context, `docker tag IMAGE:TAG ${host}/IMAGE:TAG\ndocker push ${host}/IMAGE:TAG`, (registry) => registry.pushesTo === repository.name)];
    default:
      return [
        {
          id: 'curl',
          label: 'curl',
          snippets: [
            { title: 'Terminal', code: `curl -f -u ${sh(context.username)} --upload-file FILE ${url}PATH/TO/FILE` },
          ],
        },
      ];
  }
}

// ── Using one component ──────────────────────────────────────────────────

/**
 * How to add this component to a project.
 *
 * @param via the repository to get it from: its own, or better a group that contains it, because
 *            that one usually has the dependencies of the component as well
 */
export function componentGuides(component: Component, via: Repository, context: SetupContext): Guide[] {
  const url = clientUrl(context.origin, via);
  const insecure = isInsecure(context.origin);
  const { host } = new URL(context.origin);
  const { group, name, version } = component;
  switch (component.format) {
    case 'maven2': {
      const type = mavenType(component);
      return [
        {
          id: 'maven',
          label: 'Maven',
          snippets: [
            {
              title: 'pom.xml',
              code: [
                '<dependency>',
                `  <groupId>${xml(group)}</groupId>`,
                `  <artifactId>${xml(name)}</artifactId>`,
                `  <version>${xml(version)}</version>`,
                ...(type === 'jar' ? [] : [`  <type>${xml(type)}</type>`]),
                '</dependency>',
              ].join('\n'),
            },
            kindOf(via) === 'group' ? mavenSettings(via, context) : mavenRepository(via, context),
          ],
          note: insecure && kindOf(via) !== 'group' ? INSECURE_MAVEN : undefined,
        },
        {
          id: 'gradle',
          label: 'Gradle',
          snippets: [
            {
              title: 'build.gradle.kts',
              code: `dependencies {\n    implementation(${JSON.stringify(`${group}:${name}:${version}${type === 'jar' ? '' : `@${type}`}`)})\n}`,
            },
            gradleRepository(via, context),
          ],
        },
      ];
    }
    case 'npm': {
      const fullName = group ? `${group}/${name}` : name;
      // A scope can have a registry of its own. Then its dependencies still come from the usual one.
      const option = group && kindOf(via) === 'hosted' ? `--${group}:registry` : '--registry';
      return [
        {
          id: 'npm',
          label: 'npm',
          snippets: [
            { title: 'Terminal', code: `npm install ${sh(`${fullName}@${version}`)} ${sh(option)}=${url}` },
            {
              title: '.npmrc, once per project',
              code: `${option.slice(2)}=${url}`,
            },
          ],
          note:
            !group && kindOf(via) === 'hosted'
              ? 'Dependencies of the package are looked up in this repository as well. A group that also contains npmjs.org has them.'
              : undefined,
        },
      ];
    }
    case 'pypi':
      return [
        {
          id: 'pip',
          label: 'pip',
          snippets: [
            {
              title: 'Terminal',
              code: `pip install ${sh(`${name}==${version}`)} --index-url ${url}${insecure ? ` --trusted-host ${host}` : ''}`,
            },
            {
              title: 'requirements.txt',
              code: `--index-url ${url}\n${insecure ? `--trusted-host ${host}\n` : ''}${name}==${version}`,
            },
          ],
        },
      ];
    case 'nuget':
      return [
        {
          id: 'nuget',
          label: '.NET',
          snippets: [
            { title: 'Terminal', code: `dotnet add package ${sh(name)} --version ${sh(version)} --source ${url}` },
            { title: 'Project file', code: `<PackageReference Include="${xml(name)}" Version="${xml(version)}" />` },
            { title: 'Add the source, once per machine', code: nugetSource(via, context) },
          ],
        },
      ];
    case 'docker':
      return [dockerGuide(via, context, `docker pull ${host}/${sh(imageReference(component))}`)];
    default:
      return component.assets.length === 0
        ? []
        : [
            {
              id: 'curl',
              label: 'curl',
              snippets: [
                {
                  title: 'Terminal',
                  code: component.assets.map((asset) => `curl -fLO ${assetUrl(context.origin, via.name, asset.path)}`).join('\n'),
                },
              ],
              note: `If anonymous access is off, add -u ${sh(context.username)}.`,
            },
          ];
  }
}

function imageReference({ group, name, version }: Component): string {
  return `${group ? `${group}/` : ''}${name}${version.startsWith('sha256:') ? '@' : ':'}${version}`;
}

/** `null` if Docker clients cannot reach the repository at this address. */
export function pullCommand(component: Component, via: Repository, context: SetupContext): string | null {
  return context.docker?.pullsFrom.includes(via.name)
    ? `docker pull ${new URL(context.origin).host}/${sh(imageReference(component))}`
    : null;
}

/**
 * Up to 0.12.0 a file was stored the way the client had written its address, such as `a%20b.txt`.
 * What is encoded already must not be encoded again.
 */
export function assetUrl(origin: string, repository: string, path: string): string {
  const encoded = path.split('/').map(encodeURIComponent).join('/');
  return repositoryUrl(origin, repository) + encoded.replace(/%25([0-9A-F]{2})/gi, '%$1');
}

/** `jar` unless the component has none; then what it has instead, such as `war` or `pom`. */
export function mavenType(component: Component): string {
  const types = component.assets
    .map((asset: Asset) => fileName(asset.path))
    .filter((name) => !/\.(sha1|sha256|sha512|md5|asc)$/.test(name) && name !== 'maven-metadata.xml')
    .map((name) => (name.endsWith('.tar.gz') ? 'tar.gz' : name.slice(name.lastIndexOf('.') + 1)));
  if (types.length === 0 || types.includes('jar')) return 'jar';
  return types.find((type) => type !== 'pom' && type !== 'module') ?? 'pom';
}

const INSECURE_MAVEN =
  'Maven 3.8.1 and later refuse repositories on plain http. Use a group as a mirror in settings.xml instead, or https.';

const INSECURE_PNPM =
  'pnpm 12 downloads packages over plain http without the login, so if anonymous access is off, it needs https.';

// ── Parts ────────────────────────────────────────────────────────────────

function mavenSettings(repository: Repository, context: SetupContext): Snippet {
  const id = xml(repository.name);
  return {
    title: '~/.m2/settings.xml, once per machine',
    code: `<settings>
  <mirrors>
    <mirror>
      <id>${id}</id>
      <mirrorOf>*</mirrorOf>
      <url>${xml(repositoryUrl(context.origin, repository.name))}</url>
    </mirror>
  </mirrors>
  <!-- Only needed if anonymous access is off -->
  <servers>
    <server>
      <id>${id}</id>
      <username>${xml(context.username)}</username>
      <password>${PASSWORD}</password>
    </server>
  </servers>
</settings>`,
  };
}

/** A mirror gets only those requests that Maven would send anyway, and Maven Central has no snapshots. */
const MAVEN_SNAPSHOTS: Snippet = {
  title: 'Also in <settings>, if you use SNAPSHOT versions',
  code: `<profiles>
  <profile>
    <id>snapshots</id>
    <repositories>
      <repository>
        <id>central</id>
        <url>https://repo.maven.apache.org/maven2</url>
        <snapshots><enabled>true</enabled></snapshots>
      </repository>
    </repositories>
  </profile>
</profiles>
<activeProfiles>
  <activeProfile>snapshots</activeProfile>
</activeProfiles>`,
};

function mavenRepository(repository: Repository, context: SetupContext): Snippet {
  return {
    title: 'pom.xml, once per project',
    code: `<repositories>
  <repository>
    <id>${xml(repository.name)}</id>
    <url>${xml(repositoryUrl(context.origin, repository.name))}</url>
  </repository>
</repositories>`,
  };
}

function mavenLogin(repository: Repository, context: SetupContext): Snippet {
  return {
    title: '~/.m2/settings.xml, if anonymous access is off',
    code: `<settings>
  <servers>
    <server>
      <id>${xml(repository.name)}</id>
      <username>${xml(context.username)}</username>
      <password>${PASSWORD}</password>
    </server>
  </servers>
</settings>`,
  };
}

function gradleRepository(repository: Repository, context: SetupContext): Snippet {
  return {
    title: 'settings.gradle.kts, once per project',
    code: `dependencyResolutionManagement {
    repositories {
        maven {
            url = uri("${repositoryUrl(context.origin, repository.name)}")${insecureGradle(context.origin, 12)}
            // Only needed if anonymous access is off, with megarepoPassword in ~/.gradle/gradle.properties:
            // credentials {
            //     username = "${context.username}"
            //     password = providers.gradleProperty("megarepoPassword").get()
            // }
        }
    }
}`,
  };
}

function insecureGradle(origin: string, indent: number): string {
  return new URL(origin).protocol === 'http:' ? `\n${' '.repeat(indent)}isAllowInsecureProtocol = true` : '';
}

/** Without `tr`, the base64 of Linux breaks lines after 76 characters, and long passwords do not work. */
function npmLogin(url: string, context: SetupContext): string {
  const scope = url.replace(/^https?:/, '');
  return `npm config set "${scope}:_auth" "$(printf %s '${context.username}:${PASSWORD}' | base64 | tr -d '\\n')"`;
}

/** Yarn 2 and later have a configuration of their own, and read nothing of .npmrc. */
function yarnConfiguration(setting: string, url: string, context: SetupContext, comment?: string): Snippet {
  return {
    title: '.yarnrc.yml, next to package.json',
    code: [
      `${setting}: "${url}"`,
      ...(new URL(context.origin).protocol === 'http:'
        ? ['unsafeHttpWhitelist:', `  - "${new URL(context.origin).hostname}"`]
        : []),
      ...(comment ? [`# ${comment}`] : []),
      `npmAuthIdent: "${context.username}:${PASSWORD}"`,
      'npmAlwaysAuth: true',
    ].join('\n'),
  };
}

const YARN_AGE_GATE =
  'Yarn leaves out versions that are less than a day old, your own as well. Add their names to npmPreapprovedPackages, for example "@my-scope/*".';

function nugetSource(repository: Repository, context: SetupContext): string {
  return [
    `dotnet nuget add source ${clientUrl(context.origin, repository)} \\`,
    `  --name ${repository.name} --username ${sh(context.username)} --password '${PASSWORD}' \\`,
    `  --store-password-in-clear-text${new URL(context.origin).protocol === 'http:' ? ' --allow-insecure-connections' : ''}`,
  ].join('\n');
}

function dockerGuide(
  repository: Repository,
  context: SetupContext,
  command: string,
  isReachable: (registry: DockerRegistry) => boolean = (registry) => registry.pullsFrom.includes(repository.name),
): Guide {
  const { host } = new URL(context.origin);
  const guide = { id: 'docker', label: 'Docker' };
  if (context.docker && !isReachable(context.docker)) {
    return {
      ...guide,
      snippets: [],
      note:
        `Docker clients always ask for /v2/ at the root of a host, and here that is ${context.docker.name}. ` +
        `To reach ${repository.name}, give it a host name or port of its own in your reverse proxy and map /v2/ there to ` +
        `/repository/${repository.name}/v2/, or make it the default with megarepo.docker.default-repository. ` +
        'The nginx guide in the documentation has the configuration for it.',
    };
  }
  return {
    ...guide,
    snippets: [
      { title: 'Log in once', code: `docker login ${host} -u ${sh(context.username)}` },
      { title: 'Terminal', code: command },
    ],
    note: isInsecure(context.origin)
      ? `Docker refuses plain http. Add "${host}" to insecure-registries in the daemon.json of the client, or use https.`
      : undefined,
  };
}
