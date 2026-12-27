import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import { useLoad } from '../lib/useLoad';
import type { RoutingRuleXO } from '../types/api';
import { Field, Select, TextInput } from './Field';

/**
 * Which routing rule decides what a proxy repository may ask its upstream for.
 *
 * Whoever may change the settings of a repository may assign a rule, but only administrators may
 * list them. Everybody else types the name, as with the blob store of a new repository.
 */
export default function RoutingRuleField({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const { isAdmin } = useAuth();
  const rules = useLoad(
    () => (isAdmin ? api.get<RoutingRuleXO[]>('/routing-rules') : Promise.resolve<RoutingRuleXO[]>([])),
    [isAdmin],
  );
  const known = Array.isArray(rules.data) ? rules.data : [];
  const names = known.map((rule) => rule.name);
  // The stored one stays selectable, also if the list could not be loaded.
  const options = value && !names.includes(value) ? [value, ...names] : names;
  const selected = known.find((rule) => rule.name === value);

  let hint = 'The upstream is asked for every path.';
  if (!isAdmin) {
    hint =
      'The name of a rule that decides which paths the upstream is asked for. Leave it empty for every path. Listing the rules needs the administrator role.';
  } else if (selected) {
    hint = `${selected.mode === 'BLOCK' ? 'Never asks' : 'Only asks'} the upstream for: ${selected.matchers.join(', ')}`;
  } else if (value) {
    hint = rules.loading ? 'Loading the paths of this rule.' : 'The paths of this rule could not be loaded.';
  }

  return (
    <Field label="Routing Rule" hint={hint} className="max-w-md">
      {(field) =>
        isAdmin ? (
          <Select {...field} value={value} onChange={(event) => onChange(event.target.value)}>
            <option value="">None</option>
            {options.map((name) => (
              <option key={name} value={name}>
                {name}
              </option>
            ))}
          </Select>
        ) : (
          <TextInput {...field} value={value} onChange={(event) => onChange(event.target.value)} />
        )
      }
    </Field>
  );
}
