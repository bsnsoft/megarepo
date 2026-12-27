import { useEffect, useRef, useState } from 'react';
import { copyText } from '../lib/clipboard';
import Button, { IconButton } from './Button';
import Icon from './Icon';
import { useToast } from './Toast';

/**
 * @param what what is copied, as in "Copy URL". Without `showLabel` it is the name of the symbol.
 */
export default function CopyButton({
  text,
  what,
  showLabel = false,
}: {
  text: string;
  what: string;
  showLabel?: boolean;
}) {
  const { showToast } = useToast();
  const [copied, setCopied] = useState(false);
  const timer = useRef<number | undefined>(undefined);

  useEffect(() => () => window.clearTimeout(timer.current), []);

  async function copy() {
    if (await copyText(text)) {
      setCopied(true);
      window.clearTimeout(timer.current);
      timer.current = window.setTimeout(() => setCopied(false), 2000);
    } else {
      showToast('error', 'The browser did not allow copying. Select the text and copy it by hand.');
    }
  }

  const announcement = (
    <span className="sr-only" role="status">
      {copied ? 'Copied' : ''}
    </span>
  );
  if (showLabel) {
    return (
      <>
        <Button size="sm" onClick={() => void copy()} aria-label={`Copy ${what}`}>
          <Icon name={copied ? 'check' : 'copy'} size={13} />
          {copied ? 'Copied' : 'Copy'}
        </Button>
        {announcement}
      </>
    );
  }
  return (
    <>
      <IconButton
        label={copied ? 'Copied' : `Copy ${what}`}
        onClick={(event) => {
          event.stopPropagation();
          void copy();
        }}
      >
        <Icon name={copied ? 'check' : 'copy'} size={14} className={copied ? 'text-emerald-700' : ''} />
      </IconButton>
      {announcement}
    </>
  );
}

/** Something to paste into a file or a terminal. */
export function CodeBlock({ code, title, what }: { code: string; title?: string; what?: string }) {
  return (
    <figure className="overflow-hidden rounded-md border border-gray-200">
      <figcaption className="flex items-center justify-between gap-3 border-b border-gray-200 bg-gray-50 py-1 pl-3 pr-1.5 text-xs text-gray-600">
        <span className="min-w-0 truncate" title={title}>
          {title}
        </span>
        <CopyButton text={code} what={what ?? title ?? 'text'} showLabel />
      </figcaption>
      <pre className="overflow-x-auto bg-slate-900 px-3 py-2.5 font-mono text-xs leading-relaxed text-slate-100" tabIndex={0}>
        <code className="text-xs">{code}</code>
      </pre>
    </figure>
  );
}
