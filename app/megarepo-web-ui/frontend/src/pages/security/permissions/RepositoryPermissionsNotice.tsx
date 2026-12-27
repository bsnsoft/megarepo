import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { api } from '../../../api/client';
import { useAuth } from '../../../auth/AuthContext';
import type { RepositoryPermissionSettings } from '../../../types/api';

/**
 * Tells an administrator that roles have no effect on repositories yet, and where to
 * change that. An installation from before 0.12.0 stays like this until somebody
 * decides, and nothing else in the UI gives it away.
 */
export default function RepositoryPermissionsNotice() {
  const { isAdmin } = useAuth();
  const [enforced, setEnforced] = useState(true);

  useEffect(() => {
    if (!isAdmin) {
      return;
    }
    api
      .get<RepositoryPermissionSettings>('/security/repository-permissions')
      .then((settings) => setEnforced(settings.enforced !== false))
      .catch(() => setEnforced(true));
  }, [isAdmin]);

  if (enforced) {
    return null;
  }
  return (
    <div role="status" className="rounded-md border border-amber-300 bg-amber-50 px-4 py-3 mb-6 text-sm text-amber-900">
      <strong>Repository permissions are not enforced.</strong> Every account can read, publish and delete in every
      repository, whatever its roles say.{' '}
      <Link to="/admin/repository-permissions" className="font-semibold underline">
        See who would lose access and turn them on
      </Link>
    </div>
  );
}
