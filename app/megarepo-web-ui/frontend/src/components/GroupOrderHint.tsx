import { kindOf, proxyBeforeHosted } from '../lib/formats';
import type { Repository } from '../types/api';
import Button from './Button';
import Notice from './Notice';

/**
 * Shown while the members of a group are edited, as long as a proxy stands before a
 * hosted repository; see `proxyBeforeHosted`.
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
  const isHosted = (name: string) =>
    repositories.some((candidate) => candidate.name === name && kindOf(candidate) === 'hosted');
  const proxy = proxyBeforeHosted(members, repositories);
  if (!proxy) return null;

  return (
    <Notice
      tone="warning"
      className="mb-2"
      title={`${proxy} is asked before a hosted repository.`}
    >
      <p>
        If its upstream has a package with the same name as one of yours, clients of this group get the foreign one.
      </p>
      <Button
        size="sm"
        className="mt-2"
        onClick={() => onReorder([...members.filter(isHosted), ...members.filter((name) => !isHosted(name))])}
      >
        Move hosted repositories to the top
      </Button>
    </Notice>
  );
}
