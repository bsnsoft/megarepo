import { useId, useRef, useState } from 'react';
import type { Repository } from '../types/api';
import { kindOf } from '../lib/formats';
import Button, { IconButton } from './Button';
import Icon from './Icon';
import { Select } from './Field';
import GroupOrderHint from './GroupOrderHint';
import TypeBadge from './TypeBadge';

/**
 * The members of a group, in the order in which it searches them.
 *
 * Added at the end and moved with the arrows, so it works with the keyboard as well. Members that
 * cannot be chosen any more stay in the list until somebody removes them.
 */
export default function MemberPicker({
  members,
  onChange,
  repositories,
}: {
  members: string[];
  onChange: (members: string[]) => void;
  /** What there is to choose from: same format, hosted or proxy. */
  repositories: Repository[];
}) {
  const id = useId();
  const list = useRef<HTMLOListElement>(null);
  const [choice, setChoice] = useState('');
  const available = repositories.filter((candidate) => !members.includes(candidate.name));
  const selected = available.some((candidate) => candidate.name === choice) ? choice : (available[0]?.name ?? '');

  function move(index: number, by: -1 | 1) {
    const next = [...members];
    [next[index], next[index + by]] = [next[index + by], next[index]];
    onChange(next);
    // The focus goes along, so that several steps are several presses of the same key.
    requestAnimationFrame(() => {
      const row = list.current?.children[index + by];
      const buttons = row?.querySelectorAll<HTMLButtonElement>('button') ?? [];
      const button = buttons[by === -1 ? 0 : 1];
      (button?.disabled ? buttons[by === -1 ? 1 : 0] : button)?.focus();
    });
  }

  return (
    <div role="group" aria-labelledby={`${id}-label`} aria-describedby={`${id}-hint`} className="max-w-xl">
      <h3 id={`${id}-label`} className="text-sm font-medium text-gray-800">
        Group Members
      </h3>
      <p id={`${id}-hint`} className="mb-2 mt-0.5 text-xs text-gray-500">
        A group searches its members from top to bottom. If several have the same file, the first one delivers it.
      </p>

      {members.length > 0 ? (
        <ol ref={list} className="mb-2 divide-y divide-gray-100 rounded-md border border-gray-200">
          {members.map((name, index) => {
            const repository = repositories.find((candidate) => candidate.name === name);
            return (
              <li key={name} className="flex items-center gap-2 px-2.5 py-1.5 text-sm">
                <span className="w-5 text-right tabular-nums text-gray-500">{index + 1}</span>
                <span className="min-w-0 flex-1 break-words font-medium text-gray-900">{name}</span>
                {repository && <TypeBadge type={repository.type} />}
                {repository && !repository.online && <span className="text-xs text-gray-600">Offline</span>}
                <IconButton label={`Move ${name} up`} disabled={index === 0} onClick={() => move(index, -1)}>
                  <Icon name="arrowUp" size={14} />
                </IconButton>
                <IconButton
                  label={`Move ${name} down`}
                  disabled={index === members.length - 1}
                  onClick={() => move(index, 1)}
                >
                  <Icon name="arrowDown" size={14} />
                </IconButton>
                <IconButton
                  label={`Remove ${name}`}
                  onClick={() => onChange(members.filter((member) => member !== name))}
                >
                  <Icon name="close" size={14} />
                </IconButton>
              </li>
            );
          })}
        </ol>
      ) : (
        <p className="mb-2 rounded-md border border-dashed border-gray-300 px-3 py-2 text-sm text-gray-600">
          No members yet. An empty group delivers nothing.
        </p>
      )}

      <GroupOrderHint members={members} repositories={repositories} onReorder={onChange} />

      {available.length > 0 ? (
        <div className="flex flex-wrap gap-2">
          <Select
            aria-label="Repository to add"
            className="min-w-0 flex-1"
            value={selected}
            onChange={(event) => setChoice(event.target.value)}
          >
            {available.map((candidate) => (
              <option key={candidate.name} value={candidate.name}>
                {candidate.name} ({kindOf(candidate)})
              </option>
            ))}
          </Select>
          <Button onClick={() => onChange([...members, selected])}>Add member</Button>
          {available.length > 1 && (
            <Button onClick={() => onChange([...members, ...hostedFirst(available)])}>Add all {available.length}</Button>
          )}
        </div>
      ) : (
        <p className="text-xs text-gray-600">
          {members.length > 0
            ? 'All hosted and proxy repositories of this format are members.'
            : 'There is no hosted or proxy repository of this format yet. Create one first.'}
        </p>
      )}
    </div>
  );
}

function hostedFirst(repositories: Repository[]): string[] {
  const isProxy = (repository: Repository) => (kindOf(repository) === 'proxy' ? 1 : 0);
  return [...repositories].sort((a, b) => isProxy(a) - isProxy(b)).map((repository) => repository.name);
}
