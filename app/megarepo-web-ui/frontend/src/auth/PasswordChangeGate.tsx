import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { api } from '../api/client';
import ErrorState from '../components/ErrorState';
import LoadingSpinner from '../components/LoadingSpinner';
import type { ApiUser } from '../types/api';
import { useAuth } from './AuthContext';
import ChangePasswordPage from './ChangePasswordPage';

type Check = 'pending' | 'required' | 'done' | 'failed';

/**
 * Stands between the login and the application while the account still has a
 * password it was given rather than one its owner chose.
 *
 * It wraps the whole application instead of being a page of its own, so there is no
 * address that leads past it: whatever route is opened, by a click, a bookmark or a
 * reload, this decides first. The answer comes from the server on every load. The
 * token cannot give it — it outlives the change, and an account can be told to
 * change its password while a session is open.
 *
 * This is about the web UI only. The server deliberately lets such an account use
 * the API and Basic Auth, so that scripts keep working; what it does enforce is that
 * the new password is neither the old one nor the public default.
 */
export default function PasswordChangeGate({ children }: { children: ReactNode }) {
  const { logout } = useAuth();
  const [check, setCheck] = useState<Check>('pending');
  const [error, setError] = useState('');

  const load = useCallback(async () => {
    setCheck('pending');
    try {
      const me = await api.get<ApiUser>('/security/users/me');
      setCheck(me.status === 'CHANGE_PASSWORD' ? 'required' : 'done');
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : 'Your account could not be loaded.');
      setCheck('failed');
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  if (check === 'done') {
    return <>{children}</>;
  }
  if (check === 'required') {
    return <ChangePasswordPage onChanged={() => setCheck('done')} />;
  }
  return (
    <div className="min-h-full flex flex-col items-center justify-center py-20">
      {check === 'pending' ? (
        <LoadingSpinner />
      ) : (
        <>
          {/* Not a reason to let anybody through: the question is still open. */}
          <ErrorState title="Failed to load your account" message={error} onRetry={() => void load()} />
          <button
            type="button"
            onClick={logout}
            className="text-sm font-medium text-gray-600 hover:text-gray-900 underline"
          >
            Sign out
          </button>
        </>
      )}
    </div>
  );
}
