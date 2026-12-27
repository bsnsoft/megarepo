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
 * What the account may do with a repository, for the controls to offer. The server decides;
 * this only keeps the pages from offering what it would refuse. All of them ask here.
 */
export function useRepositoryAccess(): (repository: Pick<Repository, 'type'>) => RepositoryAccess {
  const { isAdmin } = useAuth();
  return (repository) => ({
    upload: kindOf(repository) === 'hosted',
    deleteArtifacts: isAdmin,
    edit: true,
    delete: isAdmin,
  });
}
