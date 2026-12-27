import { useState } from 'react';
import { installGuides } from '../lib/clientSetup';
import { FORMATS, kindOf } from '../lib/formats';
import { useSetupContext } from '../lib/useSetupContext';
import type { Repository } from '../types/api';
import ClientSetup from './ClientSetup';
import { Field, Select } from './Field';
import { Card } from './Page';

const LAST = 'megarepo.setup.repository';

/** From "which repository" to the lines to paste, without having to know where they are explained. */
export default function SetupCard({ repositories }: { repositories: Repository[] }) {
  const usable = repositories.filter((repository) => repository.online);
  const [choice, setChoice] = useState(() => localStorage.getItem(LAST));
  // A group is what most people should use, so the first one is suggested.
  const repository =
    usable.find((candidate) => candidate.name === choice) ??
    usable.find((candidate) => kindOf(candidate) === 'group') ??
    usable[0];
  const context = useSetupContext(repository?.format === 'docker');
  if (!repository) return null;
  return (
    <Card title="Set up your tools">
      <Field label="Repository" className="mb-4 max-w-md">
        {(field) => (
          <Select
            {...field}
            value={repository.name}
            onChange={(event) => {
              setChoice(event.target.value);
              localStorage.setItem(LAST, event.target.value);
            }}
          >
            {FORMATS.map((format) => {
              const options = usable
                .filter((candidate) => candidate.format === format.value)
                .sort((a, b) => a.type.localeCompare(b.type) || a.name.localeCompare(b.name));
              return (
                options.length > 0 && (
                  <optgroup key={format.value} label={format.label}>
                    {options.map((candidate) => (
                      <option key={candidate.name} value={candidate.name}>
                        {candidate.name} ({kindOf(candidate)})
                      </option>
                    ))}
                  </optgroup>
                )
              );
            })}
          </Select>
        )}
      </Field>
      <ClientSetup guides={installGuides(repository, context)} label="Tool" />
    </Card>
  );
}
