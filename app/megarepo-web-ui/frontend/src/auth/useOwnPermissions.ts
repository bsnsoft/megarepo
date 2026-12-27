import { useEffect, useState } from 'react';
import { api } from '../api/client';

/** What the caller may do that does not depend on an existing repository. */
export interface OwnPermissions {
  createRepositories: boolean;
}

/**
 * Decides what to show, nothing else: the server checks every request itself. So it says
 * yes until the server has said no.
 */
export function useOwnPermissions(): OwnPermissions {
  const [createRepositories, setCreateRepositories] = useState(true);

  useEffect(() => {
    api
      .get<Partial<OwnPermissions>>('/security/users/me/permissions')
      .then((own) => setCreateRepositories(own.createRepositories !== false))
      .catch(() => setCreateRepositories(true));
  }, []);

  return { createRepositories };
}
