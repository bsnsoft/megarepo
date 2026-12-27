import { kindOf } from '../lib/formats';
import type { Repository } from '../types/api';
import Button from './Button';
import Notice from './Notice';

/**
 * Shown while the members of a group are edited, as long as a proxy stands before a
 * hosted repository. The first member that has a package answers, so a package from
 * the public registry would win over an internal one with the same name.
 */
export default function GroupOrderHint({
  members,
  repositories,
  onReorder,
}: {
  /** Member names in the order the group asks them. */
  members: string[];
  /** Where to look up the type of a member; members it does not contain are ignored. */
  repositories: Repository[];
  onReorder: (members: string[]) => void;
}) {
  const typeOf = (name: string) => {
    const repository = repositories.find((candidate) => candidate.name === name);
    return repository && kindOf(repository);
  };
  const firstProxy = members.findIndex((name) => typeOf(name) === 'proxy');
  if (firstProxy < 0 || !members.slice(firstProxy).some((name) => typeOf(name) === 'hosted')) return null;

  return (
    <Notice
      tone="warning"
      className="mb-2"
      title={`${members[firstProxy]} is asked before a hosted repository.`}
      action={
        <Button
          size="sm"
          onClick={() =>
            onReorder([
              ...members.filter((name) => typeOf(name) === 'hosted'),
              ...members.filter((name) => typeOf(name) !== 'hosted'),
            ])
          }
        >
          Move hosted repositories to the top
        </Button>
      }
    >
      If its upstream has a package with the same name as one of yours, clients of this group get the foreign one.
    </Notice>
  );
}
