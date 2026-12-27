import { useState } from 'react';
import { api } from '../../api/client';
import { useAuth } from '../../auth/AuthContext';
import { decodeTokenClaims } from '../../auth/jwt';
import Badge, { type BadgeVariant } from '../../components/Badge';
import Button from '../../components/Button';
import ConfirmDialog from '../../components/ConfirmDialog';
import CopyButton from '../../components/CopyButton';
import { Field, TextInput } from '../../components/Field';
import Loadable from '../../components/Loadable';
import Notice from '../../components/Notice';
import Page, { Card, Fact, Facts } from '../../components/Page';
import { useToast } from '../../components/Toast';
import { errorMessage, formatDateTime } from '../../lib/format';
import { useLoad } from '../../lib/useLoad';
import type { ApiUser, TokenResponse } from '../../types/api';

const STATUS: Record<string, { label: string; variant: BadgeVariant }> = {
  ACTIVE: { label: 'Active', variant: 'success' },
  CHANGE_PASSWORD: { label: 'Password Change Required', variant: 'warning' },
  LOCKED: { label: 'Locked', variant: 'danger' },
  DISABLED: { label: 'Disabled', variant: 'danger' },
};

export default function AccountPage() {
  const profile = useLoad(() => api.get<ApiUser>('/security/users/me'), []);
  // The key is the token of the session, so a new session has a new one.
  const [session, setSession] = useState(0);
  return (
    <Page narrow title="Account" description="Your profile, your password and the key for your tools.">
      <Loadable source={profile} what="your profile">
        {(user) => {
          // Name and password of these accounts belong to the directory.
          const isLdap = user.source?.toLowerCase() === 'ldap';
          return (
            <div className="space-y-4">
              <Card title="Account Information">
                <Facts>
                  <Fact label="Username">{user.userId}</Fact>
                  <Fact label="Status">
                    <Badge variant={STATUS[user.status]?.variant}>{STATUS[user.status]?.label ?? user.status}</Badge>
                  </Fact>
                  <Fact label="Managed in">{isLdap ? 'LDAP directory' : 'MegaRepo'}</Fact>
                  <Fact label="Roles">{user.roles.length > 0 ? user.roles.join(', ') : 'None'}</Fact>
                </Facts>
              </Card>
              <ProfileCard user={user} onSaved={profile.setData} />
              {isLdap ? (
                <Card title="Password">
                  <p className="text-sm text-gray-700">
                    You sign in with the password of your LDAP account. It is changed there, not here.
                  </p>
                </Card>
              ) : (
                <PasswordCard onChanged={() => setSession((count) => count + 1)} />
              )}
              <ApiKeyCard key={session} />
            </div>
          );
        }}
      </Loadable>
    </Page>
  );
}

function ProfileCard({ user, onSaved }: { user: ApiUser; onSaved: (user: ApiUser) => void }) {
  const { showToast } = useToast();
  const stored = { firstName: user.firstName ?? '', lastName: user.lastName ?? '', emailAddress: user.emailAddress ?? '' };
  const [form, setForm] = useState(stored);
  const [errors, setErrors] = useState<Partial<typeof stored>>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const changed = (Object.keys(stored) as (keyof typeof stored)[]).some((key) => form[key] !== stored[key]);

  async function save() {
    const found: typeof errors = {};
    if (!form.firstName.trim()) found.firstName = 'Enter your first name.';
    if (!form.lastName.trim()) found.lastName = 'Enter your last name.';
    if (!form.emailAddress.trim()) found.emailAddress = 'Enter your email address.';
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;
    setSaving(true);
    try {
      const saved = await api.put<ApiUser>('/security/users/me', {
        firstName: form.firstName.trim(),
        lastName: form.lastName.trim(),
        emailAddress: form.emailAddress.trim(),
      });
      onSaved(saved);
      setForm({
        firstName: saved.firstName ?? '',
        lastName: saved.lastName ?? '',
        emailAddress: saved.emailAddress ?? '',
      });
      showToast('success', 'Profile saved');
    } catch (error) {
      setFailure(errorMessage(error, 'The profile could not be saved.'));
    } finally {
      setSaving(false);
    }
  }

  const field = (key: keyof typeof stored, label: string, type = 'text') => (
    <Field label={label} error={errors[key]}>
      {(control) => (
        <TextInput
          {...control}
          type={type}
          value={form[key]}
          onChange={(event) => {
            setForm({ ...form, [key]: event.target.value });
            setErrors({ ...errors, [key]: undefined });
          }}
        />
      )}
    </Field>
  );

  return (
    <Card title="Profile Information">
      <form
        noValidate
        className="space-y-4"
        onSubmit={(event) => {
          event.preventDefault();
          void save();
        }}
      >
        {failure && (
          <Notice tone="danger" title="The profile was not saved">
            {failure}
          </Notice>
        )}
        <div className="grid max-w-xl gap-4 sm:grid-cols-2">
          {field('firstName', 'First Name')}
          {field('lastName', 'Last Name')}
          <div className="sm:col-span-2">{field('emailAddress', 'Email', 'email')}</div>
        </div>
        <Button type="submit" busy={saving} disabled={!changed}>
          Save Profile
        </Button>
      </form>
    </Card>
  );
}

const NO_PASSWORDS = { current: '', next: '', repeated: '' };

function PasswordCard({ onChanged }: { onChanged: () => void }) {
  const { showToast } = useToast();
  const { user, login } = useAuth();
  const [form, setForm] = useState(NO_PASSWORDS);
  const [errors, setErrors] = useState<Partial<typeof NO_PASSWORDS>>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  async function save() {
    const found: typeof errors = {};
    if (!form.current) found.current = 'Enter your current password.';
    if (form.next.length < 8) found.next = 'The new password must have at least 8 characters.';
    if (form.next !== form.repeated) found.repeated = 'The two passwords are not the same.';
    setErrors(found);
    setFailure(null);
    if (Object.keys(found).length > 0) return;
    setSaving(true);
    try {
      await api.put('/security/users/me/change-password', { currentPassword: form.current, password: form.next });
      // The change has ended every session of the account, this one included. If the new one
      // cannot be started, the next request leads to the login page.
      await login(user?.username ?? '', form.next).catch(() => undefined);
      setForm(NO_PASSWORDS);
      onChanged();
      showToast('success', 'Password changed. Update it, and the API key, in your tools as well.');
    } catch (error) {
      setFailure(errorMessage(error, 'The password could not be changed.'));
    } finally {
      setSaving(false);
    }
  }

  const field = (key: keyof typeof NO_PASSWORDS, label: string, hint?: string) => (
    <Field label={label} error={errors[key]} hint={hint}>
      {(control) => (
        <TextInput
          {...control}
          type="password"
          autoComplete={key === 'current' ? 'current-password' : 'new-password'}
          value={form[key]}
          onChange={(event) => {
            setForm({ ...form, [key]: event.target.value });
            setErrors({ ...errors, [key]: undefined });
          }}
        />
      )}
    </Field>
  );

  return (
    <Card title="Change Password">
      <form
        noValidate
        className="max-w-sm space-y-4"
        onSubmit={(event) => {
          event.preventDefault();
          void save();
        }}
      >
        {failure && (
          <Notice tone="danger" title="The password was not changed">
            {failure}
          </Notice>
        )}
        {field('current', 'Current Password')}
        {field('next', 'New Password', 'At least 8 characters.')}
        {field('repeated', 'Confirm New Password')}
        <Button type="submit" busy={saving}>
          Change Password
        </Button>
      </form>
    </Card>
  );
}

/** The key is the token of the session. It is only shown after the password was entered again. */
function ApiKeyCard() {
  const { showToast } = useToast();
  const [key, setKey] = useState(() => api.getToken());
  const [unlocked, setUnlocked] = useState(false);
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const expiresAt = decodeTokenClaims(key)?.expiresAt;

  async function unlock() {
    if (!password) {
      setError('Enter your password.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await api.post('/security/users/me/verify-password', { password });
      setUnlocked(true);
      setPassword('');
    } catch (reason) {
      setError(errorMessage(reason, 'The password is not correct.'));
    } finally {
      setBusy(false);
    }
  }

  async function regenerate() {
    try {
      const { token } = await api.post<TokenResponse>('/security/auth/regenerate-token');
      api.setToken(token); // keep the UI session on the fresh token
      setKey(token);
      // The user just generated this key, so show it immediately (no re-prompt).
      setUnlocked(true);
      showToast('success', 'New API key generated');
    } catch (reason) {
      showToast('error', errorMessage(reason, 'Failed to generate a new API key'));
    }
    setConfirming(false);
  }

  return (
    <Card
      title="API Key"
      description="For NuGet, and as a bearer token or password for other tools. Whoever has it can act as you."
    >
      <div className="space-y-4">
        {unlocked && key ? (
          <Field
            label="Your API key"
            hint={
              expiresAt
                ? `Valid until ${formatDateTime(expiresAt.toISOString())}. For build servers, a user name and password in the configuration of the tool is the better choice.`
                : undefined
            }
          >
            {(field) => (
              <span className="flex items-center gap-2">
                <TextInput
                  {...field}
                  readOnly
                  className="min-w-0 flex-1 font-mono"
                  value={key}
                  onFocus={(event) => event.currentTarget.select()}
                />
                <CopyButton text={key} what="API key" showLabel />
                <Button size="sm" onClick={() => setUnlocked(false)}>
                  Hide key
                </Button>
              </span>
            )}
          </Field>
        ) : (
          <form
            noValidate
            onSubmit={(event) => {
              event.preventDefault();
              void unlock();
            }}
          >
            <Field label="Confirm your password to see the key" error={error}>
              {(field) => (
                <span className="flex max-w-md items-center gap-2">
                  <TextInput
                    {...field}
                    type="password"
                    autoComplete="current-password"
                    value={password}
                    onChange={(event) => {
                      setPassword(event.target.value);
                      setError(null);
                    }}
                  />
                  <Button type="submit" busy={busy}>
                    Show key
                  </Button>
                </span>
              )}
            </Field>
          </form>
        )}
        <Button onClick={() => setConfirming(true)}>Generate new key</Button>
      </div>
      {/* Confirmation: tools have to be updated, and the old key is not revoked, which many would expect. */}
      <ConfirmDialog
        open={confirming}
        title="Generate a new API key?"
        message={
          <p>
            The current key is not revoked: it works until it expires
            {expiresAt ? `, on ${formatDateTime(expiresAt.toISOString())}` : ''}. Tools that use it need the new one from
            then on.
          </p>
        }
        variant="primary"
        confirmLabel="Generate new key"
        onConfirm={regenerate}
        onCancel={() => setConfirming(false)}
      />
    </Card>
  );
}
