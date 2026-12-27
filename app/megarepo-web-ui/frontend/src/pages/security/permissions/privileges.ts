/**
 * Privileges as Nexus names them, taken apart into something a person can tick.
 *
 * `nx-repository-view-<format>-<repository>-<action>` is about the content of a
 * repository, `nx-repository-admin-…` about the repository itself. The server reads
 * the same names (`Grant.java`). The format has no hyphen and a repository may, so
 * both ends are unambiguous.
 */

export const ACTIONS = ['browse', 'read', 'add', 'edit', 'delete'] as const;

export type Action = (typeof ACTIONS)[number];

/** What a role may do in one repository, in all of a format, or in all (`*`). */
export interface Grant {
  format: string;
  repository: string;
  actions: Action[];
  /** All of `nx-repository-admin-…`: change and delete the repository. */
  settings: boolean;
}

export interface ParsedPrivileges {
  grants: Grant[];
  /** Everything that does not fit into a row, kept as it is. */
  others: string[];
}

const NAME = /^nx-repository-(view|admin)-(\*|[^-]+)-(.+)-(\*|browse|read|edit|add|delete)$/;

export function scopeKey(scope: { format: string; repository: string }): string {
  return `${scope.format}/${scope.repository}`;
}

export function parsePrivileges(names: string[]): ParsedPrivileges {
  const grants = new Map<string, Grant>();
  const others: string[] = [];

  for (const name of names.map((n) => n.trim()).filter((n) => n !== '')) {
    const match = NAME.exec(name);
    // Single permissions for settings are rare and have no column of their own.
    if (!match || (match[1] === 'admin' && match[4] !== '*')) {
      others.push(name);
      continue;
    }
    const [, kind, writtenFormat, repository, action] = match;
    const format = writtenFormat === 'maven' ? 'maven2' : writtenFormat;
    const key = scopeKey({ format, repository });
    const grant = grants.get(key) ?? { format, repository, actions: [], settings: false };
    if (kind === 'admin') {
      grant.settings = true;
    } else {
      const added = action === '*' ? ACTIONS : [action as Action];
      grant.actions = ACTIONS.filter((a) => grant.actions.includes(a) || added.includes(a));
    }
    grants.set(key, grant);
  }
  return { grants: [...grants.values()], others };
}

export function formatPrivileges({ grants, others }: ParsedPrivileges): string[] {
  const names = grants.flatMap(({ format, repository, actions, settings }) => [
    ...(actions.length === ACTIONS.length ? ['*'] : actions).map(
      (action) => `nx-repository-view-${format}-${repository}-${action}`,
    ),
    ...(settings ? [`nx-repository-admin-${format}-${repository}-*`] : []),
  ]);
  return [...names, ...others.map((name) => name.trim()).filter((name) => name !== '')];
}
