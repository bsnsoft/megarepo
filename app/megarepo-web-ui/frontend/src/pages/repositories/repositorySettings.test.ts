import { describe, expect, it } from 'vitest';
import { group, repository } from '../../test/fixtures';
import { attributesOf, newSettings, settingsOf, storedCredentialsOf, validateName, validateSettings } from './repositorySettings';

describe('settings of a repository', () => {
  /** 0 means "always ask the upstream". It became the default of a day when it was saved. */
  it('keeps a cache time of 0', () => {
    const attributes = attributesOf('proxy', { ...newSettings('npm'), cacheTtlMinutes: '0', metadataCacheTtlMinutes: '0' });
    expect(attributes.proxy).toMatchObject({ cacheTtlMinutes: 0, metadataCacheTtlMinutes: 0 });
  });

  it('refuses a cache time that is no number instead of replacing it', () => {
    const settings = { ...newSettings('npm'), cacheTtlMinutes: '', metadataCacheTtlMinutes: '1.5' };
    expect(Object.keys(validateSettings('proxy', settings, null))).toEqual(['cacheTtlMinutes', 'metadataCacheTtlMinutes']);
  });

  it('reads the names Nexus uses for the cache times', () => {
    const proxy = repository('central', 'maven2', 'proxy', { proxy: { remoteUrl: 'https://x/', contentMaxAge: 60, metadataMaxAge: 10 } });
    expect(settingsOf(proxy)).toMatchObject({ cacheTtlMinutes: '60', metadataCacheTtlMinutes: '10' });
  });

  it('keeps the upload target of a group, unless it is no member any more', () => {
    const all = group('all', 'npm', ['own', 'other'], { writableMember: 'own' });
    const settings = settingsOf(all);
    expect(attributesOf('group', settings, all.attributes)).toEqual({
      group: { memberNames: ['own', 'other'], writableMember: 'own' },
    });
    expect(attributesOf('group', { ...settings, members: ['other'] }, all.attributes)).toEqual({
      group: { memberNames: ['other'] },
    });
  });

  it('sends no credentials for a new proxy without a login', () => {
    expect(attributesOf('proxy', newSettings('npm')).proxy).not.toHaveProperty('username');
    const stored = storedCredentialsOf(repository('p', 'npm', 'proxy', { proxy: { remoteUrl: 'https://x/', username: 'a', passwordSet: true } }));
    // An empty name is what removes stored ones.
    expect(attributesOf('proxy', newSettings('npm'), {}, stored).proxy).toMatchObject({ username: '', password: '' });
  });

  it('accepts the names the server accepts', () => {
    expect(validateName('maven.releases-1.x')).toBeUndefined();
    expect(validateName('')).toMatch(/Enter/);
    expect(validateName('.hidden')).toMatch(/start with/);
    expect(validateName('with space')).toMatch(/Use letters/);
    expect(validateName('a')).toMatch(/2 to 100/);
  });
});
