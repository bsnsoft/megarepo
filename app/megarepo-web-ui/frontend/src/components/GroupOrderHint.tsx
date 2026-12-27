import type { Repository } from '../types/api';

interface GroupOrderHintProps {
  /** Member names in the order the group asks them. */
  members: string[];
  /** Where to look up the type of a member; members it does not contain are ignored. */
  repositories: Repository[];
  onReorder: (members: string[]) => void;
}

/**
 * Shown while the members of a group are edited, as long as a proxy stands before a
 * hosted repository. The first member that has a package answers, so a package from
 * the public registry would win over an internal one with the same name.
 */
export default function GroupOrderHint({ members, repositories, onReorder }: GroupOrderHintProps) {
  const typeOf = (name: string) => repositories.find((r) => r.name === name)?.type.toLowerCase();
  const firstProxy = members.findIndex((name) => typeOf(name) === 'proxy');
  if (firstProxy < 0 || !members.slice(firstProxy).some((name) => typeOf(name) === 'hosted')) {
    return null;
  }

  return (
    <div role="status" className="mt-3 max-w-2xl rounded-md border border-amber-300 bg-amber-50 px-3 py-2">
      <p className="text-xs text-amber-900">
        <strong>{members[firstProxy]} is asked before a hosted repository.</strong> If its upstream has a
        package with the same name as one of yours, clients of this group get the foreign one.
      </p>
      <button
        type="button"
        className="mt-1.5 text-xs font-medium text-amber-900 underline hover:no-underline"
        onClick={() =>
          onReorder([
            ...members.filter((name) => typeOf(name) === 'hosted'),
            ...members.filter((name) => typeOf(name) !== 'hosted'),
          ])
        }
      >
        Move hosted repositories to the top
      </button>
    </div>
  );
}
