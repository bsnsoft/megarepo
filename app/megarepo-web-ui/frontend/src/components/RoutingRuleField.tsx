import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { RoutingRuleXO } from '../types/api';

/** Which routing rule decides what a proxy repository may ask its upstream for. */
export default function RoutingRuleField({
  value,
  onChange,
}: {
  value: string;
  onChange: (value: string) => void;
}) {
  const [rules, setRules] = useState<RoutingRuleXO[]>([]);

  useEffect(() => {
    api
      .get<RoutingRuleXO[]>('/routing-rules')
      .then(setRules)
      .catch(() => setRules([]));
  }, []);

  const names = rules.map((rule) => rule.name);
  // The stored one stays selectable, also if the list could not be loaded.
  const options = value && !names.includes(value) ? [value, ...names] : names;
  const selected = rules.find((rule) => rule.name === value);

  return (
    <div className="mb-5">
      <label htmlFor="routing-rule" className="block text-sm font-medium text-gray-700 mb-1.5">
        Routing Rule
      </label>
      <select
        id="routing-rule"
        value={value}
        onChange={(e) => onChange(e.target.value)}
        aria-describedby="routing-rule-description"
        className="w-full max-w-sm px-3 py-2 border border-gray-300 rounded-md text-sm text-gray-700 bg-white focus:outline-none focus:border-blue-600 focus:ring-1 focus:ring-blue-600 transition-colors"
      >
        <option value="">None</option>
        {options.map((name) => (
          <option key={name} value={name}>
            {name}
          </option>
        ))}
      </select>
      <span id="routing-rule-description" className="text-xs text-gray-500 mt-1 block max-w-lg">
        {selected
          ? `${selected.mode === 'BLOCK' ? 'Never asks' : 'Only asks'} the upstream for: ${selected.matchers.join(', ')}`
          : 'The upstream is asked for every path.'}
      </span>
    </div>
  );
}
