import type { Repository } from '../types/api';

/** The formats MegaRepo knows, in the order they are offered. */
export const FORMATS = [
  { value: 'maven2', label: 'Maven', description: 'Java and other JVM artifacts' },
  { value: 'npm', label: 'npm', description: 'JavaScript packages' },
  { value: 'pypi', label: 'PyPI', description: 'Python packages' },
  { value: 'nuget', label: 'NuGet', description: '.NET packages' },
  { value: 'docker', label: 'Docker', description: 'Container images and OCI artifacts' },
  { value: 'raw', label: 'Raw', description: 'Files of any kind' },
] as const;

export function formatLabel(format: string | null | undefined): string {
  return FORMATS.find((candidate) => candidate.value === format)?.label ?? format ?? '';
}

/** The API writes types in capitals. */
export type RepositoryKind = 'hosted' | 'proxy' | 'group';

export function kindOf(repository: Pick<Repository, 'type'>): RepositoryKind {
  return repository.type.toLowerCase() as RepositoryKind;
}

export function membersOf(repository: Repository): string[] {
  const group = repository.attributes?.group as { memberNames?: unknown } | undefined;
  return Array.isArray(group?.memberNames) ? (group.memberNames as string[]) : [];
}

/** The groups that deliver what is in this repository. */
export function groupsWith(name: string, repositories: Repository[]): Repository[] {
  return repositories.filter((candidate) => kindOf(candidate) === 'group' && membersOf(candidate).includes(name));
}

/** What a component calls its first coordinate. */
export function groupTerm(format: string): string {
  switch (format) {
    case 'maven2':
      return 'Group ID';
    case 'npm':
      return 'Scope';
    case 'docker':
      return 'Namespace';
    default:
      return 'Group';
  }
}

/** The full name as its own tools write it. */
export function componentName(component: { format: string; group?: string | null; name: string }): string {
  if (!component.group) return component.name;
  return component.format === 'maven2' ? `${component.group}:${component.name}` : `${component.group}/${component.name}`;
}
