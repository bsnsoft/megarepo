import { useState, type FormEvent } from 'react';
import { api } from '../api/client';
import { useToast } from '../components/Toast';
import { useAuth } from './AuthContext';

const MIN_LENGTH = 8;

const inputClass =
  'w-full px-3 py-2 border border-gray-500 rounded-md text-sm text-gray-900 bg-white ' +
  'focus:outline-none focus:border-blue-600 focus:ring-2 focus:ring-blue-600';

interface Props {
  /** Called once the server has accepted the new password. */
  onChanged: () => void;
}

/**
 * Asks for a new password before anything else. The only other way out is signing
 * out; see {@link PasswordChangeGate}.
 */
export default function ChangePasswordPage({ onChanged }: Props) {
  const { user, login, logout } = useAuth();
  const { showToast } = useToast();
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    if (newPassword.length < MIN_LENGTH) {
      setError(`The new password must have at least ${MIN_LENGTH} characters.`);
      return;
    }
    if (newPassword !== confirmPassword) {
      setError('The two new passwords are not the same. Please enter the new password again.');
      return;
    }

    setError('');
    setSaving(true);
    try {
      await api.put('/security/users/me/change-password', { currentPassword, password: newPassword });
    } catch (err: unknown) {
      // The fields keep their content, so only what was wrong has to be corrected.
      setError(err instanceof Error ? err.message : 'The password could not be changed. Please try again.');
      setSaving(false);
      return;
    }
    // The change has ended every session of the account, this one included. If the new one
    // cannot be started, the next request leads to the login page.
    await login(user?.username ?? '', newPassword).catch(() => undefined);
    showToast('success', 'Password changed successfully');
    onChanged();
  }

  return (
    <div className="min-h-full flex items-center justify-center bg-slate-50 px-4 py-10">
      <div className="w-full max-w-md bg-white rounded-lg border border-gray-200 p-8">
        <h1 className="text-xl font-semibold text-gray-950">Choose a new password</h1>
        <p className="text-sm text-gray-600 mt-2 mb-6">
          <span className="font-medium text-gray-800">{user?.username}</span> still has an initial
          password. Set your own to continue to MegaRepo.
        </p>

        <form onSubmit={handleSubmit} className="space-y-4">
          {/* Lets password managers file the new password under the right account. */}
          <input type="text" name="username" autoComplete="username" value={user?.username ?? ''} readOnly hidden />

          {error && (
            <div role="alert" className="rounded-md border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-700">
              {error}
            </div>
          )}

          <div>
            <label htmlFor="current-password" className="block text-sm font-medium text-gray-700 mb-1.5">
              Current password
            </label>
            <input
              id="current-password"
              type="password"
              value={currentPassword}
              onChange={(e) => setCurrentPassword(e.target.value)}
              autoComplete="current-password"
              autoFocus
              required
              className={inputClass}
            />
          </div>
          <div>
            <label htmlFor="new-password" className="block text-sm font-medium text-gray-700 mb-1.5">
              New password
            </label>
            <input
              id="new-password"
              type="password"
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
              autoComplete="new-password"
              aria-describedby="new-password-hint"
              required
              className={inputClass}
            />
            <p id="new-password-hint" className="text-[13px] text-gray-600 mt-1">
              At least {MIN_LENGTH} characters, different from the current one.
            </p>
          </div>
          <div>
            <label htmlFor="confirm-password" className="block text-sm font-medium text-gray-700 mb-1.5">
              Repeat new password
            </label>
            <input
              id="confirm-password"
              type="password"
              value={confirmPassword}
              onChange={(e) => setConfirmPassword(e.target.value)}
              autoComplete="new-password"
              required
              className={inputClass}
            />
          </div>

          <div className="flex items-center justify-between pt-2">
            <button
              type="button"
              onClick={logout}
              className="text-sm font-medium text-gray-600 hover:text-gray-900 underline"
            >
              Sign out
            </button>
            <button
              type="submit"
              disabled={saving}
              className="inline-flex items-center px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white text-sm font-medium rounded-md transition-colors disabled:opacity-50 disabled:cursor-not-allowed"
            >
              {saving ? 'Changing password...' : 'Change password'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
