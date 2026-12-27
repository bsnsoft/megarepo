import { useEffect, useState } from 'react';
import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import type { RoutingRuleXO } from '../types/api';

const INPUT_CLASS =
  'w-full max-w-sm px-3 py-2 border border-gray-300 rounded-md text-sm text-gray-700 bg-white focus:outline-none focus:border-blue-600 focus:ring-1 focus:ring-blue-600 transition-colors';

/**
 * Which routing rule decides what a proxy repository may ask its upstream for.
 *
 * Whoever may change the settings of a repository may assign a rule, but only administrators may
 * list them. Everybody else types the name, as with the blob store of a new repository.
 */
export default function RoutingRuleField({
  value,
  onChange,
}: {
  value: string;
  onChange: (value: string) => void;
}) {
  const { isAdmin } = useAuth();
  const [rules, setRules] = useState<RoutingRuleXO[] | null>(null);

  useEffect(() => {
    if (!isAdmin) {
      return;
    }
    api
      .get<RoutingRuleXO[]>('/routing-rules')
      .then(setRules)
      .catch(() => setRules([]));
  }, [isAdmin]);

  const names = (rules ?? []).map((rule) => rule.name);
  // The stored one stays selectable, also if the list could not be loaded.
  const options = value && !names.includes(value) ? [value, ...names] : names;
  const selected = rules?.find((rule) => rule.name === value);

  let description = 'The upstream is asked for every path.';
  if (!isAdmin) {
    description =
      'The name of a rule that decides which paths the upstream is asked for. Leave it empty for every path. Listing the rules needs the administrator role.';
  } else if (selected) {
    description = `${selected.mode === 'BLOCK' ? 'Never asks' : 'Only asks'} the upstream for: ${selected.matchers.join(', ')}`;
  } else if (value) {
    description = rules ? 'The paths of this rule could not be loaded.' : 'Loading…';
  }

  return (
    <div className="mb-5">
      <label htmlFor="routing-rule" className="block text-sm font-medium text-gray-700 mb-1.5">
        Routing Rule
      </label>
      {isAdmin ? (
        <select
          id="routing-rule"
          value={value}
          onChange={(e) => onChange(e.target.value)}
          aria-describedby="routing-rule-description"
          className={INPUT_CLASS}
        >
          <option value="">None</option>
          {options.map((name) => (
            <option key={name} value={name}>
              {name}
            </option>
          ))}
        </select>
      ) : (
        <input
          id="routing-rule"
          type="text"
          value={value}
          onChange={(e) => onChange(e.target.value)}
          aria-describedby="routing-rule-description"
          className={INPUT_CLASS}
        />
      )}
      <span id="routing-rule-description" className="text-xs text-gray-500 mt-1 block max-w-lg">
        {description}
      </span>
    </div>
  );
}
