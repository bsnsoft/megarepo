import type { Repository, WritePolicy } from '../../types/api';
import { defaultWritePolicy } from '../../components/WritePolicyField';
import { kindOf, membersOf, type RepositoryKind } from '../../lib/formats';

/** What can be changed about a repository, as the form holds it. */
export interface RepositorySettings {
  online: boolean;
  writePolicy: WritePolicy;
  remoteUrl: string;
  cacheTtlMinutes: string;
  metadataCacheTtlMinutes: string;
  /** The rule that decides which paths the upstream is asked for. Empty for every path. */
  routingRule: string;
  username: string;
  /** The API never returns it. Blank means "keep the stored one". */
  password: string;
  members: string[];
  /** The member that takes what is uploaded to the group. Empty if the group takes no uploads. */
  writableMember: string;
}

/** What is stored about the credentials of a proxy, without the password itself. */
export interface StoredCredentials {
  passwordStored: boolean;
  remoteUrl: string;
  /** Older repositories keep them in `proxy.authentication` instead of `proxy`. */
  inBlock: boolean;
}

export type SettingsErrors = Partial<Record<keyof RepositorySettings, string>>;

const DEFAULT_REMOTES: Record<string, string> = {
  maven2: 'https://repo1.maven.org/maven2/',
  npm: 'https://registry.npmjs.org/',
  pypi: 'https://pypi.org/simple/',
  nuget: 'https://api.nuget.org/v3/index.json',
  docker: 'https://registry-1.docker.io/',
};

const CACHE_TTL = '1440';
const METADATA_CACHE_TTL = '5';

export function newSettings(format: string): RepositorySettings {
  return {
    online: true,
    writePolicy: defaultWritePolicy(format),
    remoteUrl: DEFAULT_REMOTES[format] ?? '',
    cacheTtlMinutes: CACHE_TTL,
    metadataCacheTtlMinutes: METADATA_CACHE_TTL,
    routingRule: '',
    username: '',
    password: '',
    members: [],
    writableMember: '',
  };
}

type Attributes = Record<string, unknown>;

function section(attributes: Attributes | undefined, key: string): Attributes {
  const value = attributes?.[key];
  return value && typeof value === 'object' ? (value as Attributes) : {};
}

export function settingsOf(repository: Repository): RepositorySettings {
  const proxy = section(repository.attributes, 'proxy');
  const block = section(proxy, 'authentication');
  const text = (value: unknown, fallback: string) => (value == null ? fallback : String(value));
  return {
    online: repository.online,
    writePolicy: (section(repository.attributes, 'storage').writePolicy as WritePolicy | undefined) ?? 'ALLOW',
    remoteUrl: text(proxy.remoteUrl, ''),
    cacheTtlMinutes: text(proxy.cacheTtlMinutes ?? proxy.contentMaxAge, CACHE_TTL),
    metadataCacheTtlMinutes: text(proxy.metadataCacheTtlMinutes ?? proxy.metadataMaxAge, METADATA_CACHE_TTL),
    routingRule: text(proxy.routingRule, ''),
    username: text(proxy.username || block.username, ''),
    password: '',
    members: membersOf(repository),
    writableMember: text(section(repository.attributes, 'group').writableMember, ''),
  };
}

export function storedCredentialsOf(repository: Repository): StoredCredentials {
  const proxy = section(repository.attributes, 'proxy');
  const block = section(proxy, 'authentication');
  const inBlock = !proxy.username && !!block.username;
  return {
    passwordStored: (inBlock ? block : proxy).passwordSet === true,
    remoteUrl: String(proxy.remoteUrl ?? ''),
    inBlock,
  };
}

/** Scheme, host and port; the backend accepts a stored password only for the server it was entered for. */
function serverOf(url: string): string {
  try {
    return new URL(url).origin;
  } catch {
    return url;
  }
}

/** Whether the stored password cannot be used any more, because it belongs to another server. */
export function needsPassword(settings: RepositorySettings, stored: StoredCredentials | null): boolean {
  return (
    !!stored?.passwordStored &&
    settings.username.trim() !== '' &&
    serverOf(settings.remoteUrl) !== serverOf(stored.remoteUrl)
  );
}

export function validateSettings(
  kind: RepositoryKind,
  settings: RepositorySettings,
  stored: StoredCredentials | null,
): SettingsErrors {
  const errors: SettingsErrors = {};
  if (kind !== 'proxy') return errors;
  if (!/^https?:\/\/[^/\s]+/i.test(settings.remoteUrl.trim())) {
    errors.remoteUrl = 'Enter the complete address of the upstream, starting with https:// or http://.';
  }
  for (const key of ['cacheTtlMinutes', 'metadataCacheTtlMinutes'] as const) {
    if (!/^\d{1,8}$/.test(settings[key].trim())) errors[key] = 'Enter a number of minutes, 0 or more.';
  }
  if (needsPassword(settings, stored) && !settings.password) {
    errors.password = 'Enter the password for the new server.';
  }
  return errors;
}

/**
 * The attributes to send.
 *
 * @param before those the repository has. What the form does not know is sent back unchanged.
 */
export function attributesOf(
  kind: RepositoryKind,
  settings: RepositorySettings,
  before: Attributes = {},
  stored: StoredCredentials | null = null,
): Attributes {
  if (kind === 'hosted') {
    return { ...before, storage: { ...section(before, 'storage'), writePolicy: settings.writePolicy } };
  }
  if (kind === 'group') {
    const group: Attributes = { ...section(before, 'group'), memberNames: settings.members };
    delete group.writableMember;
    // Removing a member means that it takes no uploads for the group either.
    if (settings.members.includes(settings.writableMember)) group.writableMember = settings.writableMember;
    return { ...before, group };
  }
  const proxy: Attributes = {
    ...section(before, 'proxy'),
    remoteUrl: settings.remoteUrl.trim(),
    cacheTtlMinutes: Number(settings.cacheTtlMinutes),
    metadataCacheTtlMinutes: Number(settings.metadataCacheTtlMinutes),
  };
  // Empty takes the rule away; without the field the server would keep it.
  if (settings.routingRule || stored) proxy.routingRule = settings.routingRule.trim();
  const username = settings.username.trim();
  if (username && stored?.inBlock) {
    proxy.authentication = { username, password: settings.password };
  } else if (username || stored) {
    // An empty username is what removes stored credentials.
    proxy.username = username;
    proxy.password = settings.password;
    delete proxy.authentication;
  }
  return { ...before, proxy };
}

/** The same rule as on the server. */
export function validateName(name: string): string | undefined {
  if (!name) return 'Enter a name.';
  if (!/^[a-zA-Z0-9][a-zA-Z0-9._-]*$/.test(name)) {
    return 'Use letters, digits, dots, hyphens and underscores only, and start with a letter or digit.';
  }
  return name.length < 2 || name.length > 100 ? 'The name must have 2 to 100 characters.' : undefined;
}

export function kindLabel(kind: RepositoryKind): string {
  return { hosted: 'Hosted', proxy: 'Proxy', group: 'Group' }[kind];
}

/** What a group of this format can contain. */
export function candidatesFor(format: string, repositories: Repository[]): Repository[] {
  return repositories.filter((candidate) => candidate.format === format && kindOf(candidate) !== 'group');
}
