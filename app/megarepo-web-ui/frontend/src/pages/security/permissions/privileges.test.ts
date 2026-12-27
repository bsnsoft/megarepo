import { describe, expect, it } from 'vitest';
import { formatPrivileges, parsePrivileges } from './privileges';

describe('parsePrivileges', () => {
  it('collects what a role may do in one repository', () => {
    expect(
      parsePrivileges([
        'nx-repository-view-maven2-team-a-releases-read',
        'nx-repository-view-maven2-team-a-releases-add',
        'nx-repository-admin-maven2-team-a-releases-*',
        'nx-repository-view-*-*-browse',
      ]),
    ).toEqual({
      grants: [
        { format: 'maven2', repository: 'team-a-releases', actions: ['read', 'add'], settings: true },
        { format: '*', repository: '*', actions: ['browse'], settings: false },
      ],
      others: [],
    });
  });

  it('reads "maven", as in older documentation, and * for every action', () => {
    expect(parsePrivileges(['nx-repository-view-maven-releases-*']).grants).toEqual([
      { format: 'maven2', repository: 'releases', actions: ['browse', 'read', 'add', 'edit', 'delete'], settings: false },
    ]);
  });

  it('keeps what it cannot show as a row', () => {
    const others = ['nx-all', 'my-own-privilege', 'nx-repository-admin-npm-packages-edit'];
    expect(parsePrivileges([...others, ' '])).toEqual({ grants: [], others });
  });
});

describe('formatPrivileges', () => {
  it.each([
    [['nx-repository-view-npm-packages-browse', 'nx-repository-view-npm-packages-read']],
    [['nx-repository-view-*-*-*', 'nx-repository-admin-*-*-*', 'nx-all']],
    [[]],
  ])('gives back what was read: %j', (names) => {
    expect(formatPrivileges(parsePrivileges(names))).toEqual(names);
  });
});
