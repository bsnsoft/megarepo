import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import type { Repository } from '../types/api';
import type { DockerRegistry, SetupContext } from './clientSetup';
import { kindOf, membersOf } from './formats';
import { useLoad } from './useLoad';

/** @param docker whether the Docker address matters here; only then the server is asked for it */
export function useSetupContext(docker: boolean): SetupContext {
  const { user } = useAuth();
  const registry = useLoad(() => (docker ? loadRegistry() : Promise.resolve(null)), [docker]);
  return {
    origin: window.location.origin,
    username: user?.username || 'YOUR_USERNAME',
    docker: registry.data,
  };
}

/** `null` if this account may not see the repository that Docker clients reach. */
async function loadRegistry(): Promise<DockerRegistry | null> {
  const { defaultRepository: name } = await api.get<{ defaultRepository: string | null }>('/docker/registry');
  if (!name) return null;
  let repository: Repository;
  try {
    repository = await api.get<Repository>(`/repositories/${encodeURIComponent(name)}`);
  } catch {
    // Not created yet, or not visible to this account.
    return { name, pullsFrom: [name], pushesTo: name };
  }
  const kind = kindOf(repository);
  const group = repository.attributes?.group as { writableMember?: string } | undefined;
  return {
    name,
    pullsFrom: [name, ...membersOf(repository)],
    pushesTo: kind === 'hosted' ? name : ((kind === 'group' && group?.writableMember) || null),
  };
}
