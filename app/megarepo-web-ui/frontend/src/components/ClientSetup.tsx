import { useState } from 'react';
import type { Guide } from '../lib/clientSetup';
import { CodeBlock } from './CopyButton';
import Tabs from './Tabs';

/** Which tool somebody uses does not change from page to page, so the choice is kept. */
const TOOL_KEY = 'megarepo.tool';

/** Snippets to copy, with a tab for each tool if there is more than one. */
export default function ClientSetup({ guides, label }: { guides: Guide[]; label: string }) {
  const [tool, setTool] = useState(() => localStorage.getItem(TOOL_KEY) ?? '');
  if (guides.length === 0) return null;
  if (guides.length === 1) return <GuideContent guide={guides[0]} />;
  return (
    <Tabs
      label={label}
      active={guides.some((guide) => guide.id === tool) ? tool : guides[0].id}
      onChange={(id) => {
        setTool(id);
        localStorage.setItem(TOOL_KEY, id);
      }}
      tabs={guides.map((guide) => ({ id: guide.id, label: guide.label, content: <GuideContent guide={guide} /> }))}
    />
  );
}

function GuideContent({ guide }: { guide: Guide }) {
  return (
    <div className="space-y-3">
      {guide.snippets.map((snippet) => (
        <CodeBlock key={snippet.title} title={snippet.title} code={snippet.code} />
      ))}
      {guide.note && <p className="max-w-prose break-words text-sm text-gray-600">{guide.note}</p>}
    </div>
  );
}
