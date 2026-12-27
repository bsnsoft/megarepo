import { Checkbox, Field, Select, TextInput } from '../../components/Field';
import MemberPicker from '../../components/MemberPicker';
import RoutingRuleField from '../../components/RoutingRuleField';
import WritePolicyField from '../../components/WritePolicyField';
import { kindOf, type RepositoryKind } from '../../lib/formats';
import type { Repository } from '../../types/api';
import {
  candidatesFor,
  needsPassword,
  type RepositorySettings,
  type SettingsErrors,
  type StoredCredentials,
} from './repositorySettings';

/** The settings a repository has besides its name, for creating and for editing alike. */
export default function SettingsFields({
  format,
  kind,
  settings,
  onChange,
  errors,
  stored = null,
  repositories,
}: {
  format: string;
  kind: RepositoryKind;
  settings: RepositorySettings;
  onChange: (change: Partial<RepositorySettings>) => void;
  errors: SettingsErrors;
  stored?: StoredCredentials | null;
  /** All repositories, for choosing the members of a group. */
  repositories: Repository[];
}) {
  return (
    <>
      {kind === 'hosted' && (
        <WritePolicyField value={settings.writePolicy} onChange={(writePolicy) => onChange({ writePolicy })} />
      )}
      {kind === 'proxy' && <ProxyFields settings={settings} onChange={onChange} errors={errors} stored={stored} />}
      {kind === 'group' && (
        <GroupFields
          settings={settings}
          onChange={onChange}
          candidates={candidatesFor(format, repositories)}
        />
      )}
      <Checkbox
        label="Online"
        hint="An offline repository answers no requests. Its content is kept."
        checked={settings.online}
        onChange={(event) => onChange({ online: event.target.checked })}
      />
    </>
  );
}

function ProxyFields({
  settings,
  onChange,
  errors,
  stored,
}: {
  settings: RepositorySettings;
  onChange: (change: Partial<RepositorySettings>) => void;
  errors: SettingsErrors;
  stored: StoredCredentials | null;
}) {
  const hasUsername = settings.username.trim() !== '';
  const passwordStored = !!stored?.passwordStored;
  const passwordNeeded = needsPassword(settings, stored);
  let passwordHint: string | undefined;
  if (passwordStored) {
    if (!hasUsername) {
      passwordHint = 'The stored credentials will be removed when you save.';
    } else if (passwordNeeded) {
      passwordHint =
        'The server in the remote URL has changed. Enter its password: the stored one is only sent to the server it was entered for.';
    } else {
      passwordHint =
        'A password is stored. Leave the field blank to keep it, or clear the username to remove the credentials.';
    }
  }

  return (
    <>
      <Field
        label="Remote URL"
        hint="The upstream this repository fetches from and caches."
        error={errors.remoteUrl}
        className="max-w-xl"
      >
        {(field) => (
          <TextInput
            {...field}
            type="url"
            value={settings.remoteUrl}
            onChange={(event) => onChange({ remoteUrl: event.target.value })}
          />
        )}
      </Field>
      <fieldset className="max-w-xl">
        <legend className="mb-2 text-sm font-semibold text-gray-900">Upstream login</legend>
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Username" hint={passwordStored ? undefined : 'Only for upstreams that ask for one.'}>
            {(field) => (
              <TextInput
                {...field}
                value={settings.username}
                autoComplete="off"
                placeholder="Optional"
                onChange={(event) => onChange({ username: event.target.value })}
              />
            )}
          </Field>
          <Field label="Password" hint={passwordHint} error={errors.password}>
            {(field) => (
              <TextInput
                {...field}
                type="password"
                value={settings.password}
                autoComplete="new-password"
                required={passwordNeeded}
                placeholder={
                  passwordNeeded ? '' : passwordStored && hasUsername ? '•••••••• (unchanged)' : 'Optional'
                }
                onChange={(event) => onChange({ password: event.target.value })}
              />
            )}
          </Field>
        </div>
      </fieldset>
      <RoutingRuleField value={settings.routingRule} onChange={(routingRule) => onChange({ routingRule })} />
      <fieldset className="max-w-xl">
        <legend className="mb-2 text-sm font-semibold text-gray-900">Cache</legend>
        <div className="grid gap-4 sm:grid-cols-2">
          <Field
            label="Artifacts (minutes)"
            hint="How long a file is delivered without asking the upstream. 1440 is one day."
            error={errors.cacheTtlMinutes}
          >
            {(field) => (
              <TextInput
                {...field}
                inputMode="numeric"
                className="w-28"
                value={settings.cacheTtlMinutes}
                onChange={(event) => onChange({ cacheTtlMinutes: event.target.value })}
              />
            )}
          </Field>
          <Field
            label="Metadata (minutes)"
            hint="The same for lists of versions: how late a new version may show up."
            error={errors.metadataCacheTtlMinutes}
          >
            {(field) => (
              <TextInput
                {...field}
                inputMode="numeric"
                className="w-28"
                value={settings.metadataCacheTtlMinutes}
                onChange={(event) => onChange({ metadataCacheTtlMinutes: event.target.value })}
              />
            )}
          </Field>
        </div>
      </fieldset>
    </>
  );
}

function GroupFields({
  settings,
  onChange,
  candidates,
}: {
  settings: RepositorySettings;
  onChange: (change: Partial<RepositorySettings>) => void;
  candidates: Repository[];
}) {
  const hosted = candidates.filter(
    (candidate) => kindOf(candidate) === 'hosted' && settings.members.includes(candidate.name),
  );
  const writable = settings.members.includes(settings.writableMember) ? settings.writableMember : '';
  return (
    <>
      <MemberPicker members={settings.members} onChange={(members) => onChange({ members })} repositories={candidates} />
      <Field
        label="Uploads to this group"
        hint="With a member chosen here, clients can publish to the address of the group as well."
        className="max-w-md"
      >
        {(field) => (
          <Select
            {...field}
            value={writable}
            onChange={(event) => onChange({ writableMember: event.target.value })}
          >
            <option value="">Refused</option>
            {writable && !hosted.some((candidate) => candidate.name === writable) && (
              <option value={writable}>Go to {writable}</option>
            )}
            {hosted.map((candidate) => (
              <option key={candidate.name} value={candidate.name}>
                Go to {candidate.name}
              </option>
            ))}
          </Select>
        )}
      </Field>
    </>
  );
}
