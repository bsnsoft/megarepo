import { useAuth } from '../auth/AuthContext';
import type { Repository } from '../types/api';
import { kindOf } from './formats';

export interface RepositoryAccess {
  /** Whether it takes uploads, and this account may make them. */
  upload: boolean;
  deleteArtifacts: boolean;
  edit: boolean;
  delete: boolean;
}

/**
 * What the account may do with a repository, for the controls to offer. The server decides, and
 * says so with every repository; this only keeps the pages from offering what it would refuse.
 * All of them ask here. Without an answer, deleting is not offered and the rest is.
 */
export function useRepositoryAccess(): (repository: Pick<Repository, 'type' | 'permissions'>) => RepositoryAccess {
  const { isAdmin } = useAuth();
  return ({ type, permissions }) => ({
    upload: kindOf({ type }) === 'hosted' && permissions?.upload !== false,
    deleteArtifacts: isAdmin || permissions?.deleteArtifacts === true,
    edit: permissions?.changeSettings !== false,
    delete: isAdmin || permissions?.deleteRepository === true,
  });
}
