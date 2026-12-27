import { useEffect, useId, useRef, type KeyboardEvent, type ReactNode } from 'react';
import { IconButton } from './Button';
import Icon from './Icon';

const FOCUSABLE =
  'a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), summary, [tabindex]:not([tabindex="-1"])';

interface DialogProps {
  title: string;
  description?: ReactNode;
  onClose: () => void;
  /** While something is being saved the dialog stays: its result has to be seen. */
  busy?: boolean;
  width?: 'sm' | 'md' | 'lg' | 'xl';
  footer?: ReactNode;
  /** With this, the dialog is a form and Enter in a field submits it. */
  onSubmit?: () => void;
  children?: ReactNode;
}

const WIDTHS = { sm: 'max-w-md', md: 'max-w-xl', lg: 'max-w-3xl', xl: 'max-w-5xl' };

/**
 * Keeps the focus inside, closes with Escape, and gives the focus back to where it came from.
 * A click next to it does nothing: that would throw away what has been typed.
 */
export default function Dialog({
  title,
  description,
  onClose,
  busy = false,
  width = 'md',
  footer,
  onSubmit,
  children,
}: DialogProps) {
  const panel = useRef<HTMLDivElement>(null);
  const titleId = useId();
  const descriptionId = useId();

  useEffect(() => {
    const before = document.activeElement as HTMLElement | null;
    const element = panel.current;
    if (element && !element.contains(document.activeElement)) {
      const first =
        element.querySelector<HTMLElement>('[data-autofocus]') ??
        element.querySelector<HTMLElement>('[data-dialog-body] input:not([type="hidden"]), [data-dialog-body] select, [data-dialog-body] textarea') ??
        element;
      first.focus();
    }
    return () => before?.focus?.();
  }, []);

  function handleKeyDown(event: KeyboardEvent) {
    if (event.key === 'Escape' && !event.defaultPrevented) {
      event.stopPropagation();
      if (!busy) onClose();
      return;
    }
    if (event.key !== 'Tab' || !panel.current) return;
    const elements = [...panel.current.querySelectorAll<HTMLElement>(FOCUSABLE)];
    if (elements.length === 0) {
      event.preventDefault();
      return;
    }
    const first = elements[0];
    const last = elements[elements.length - 1];
    const active = document.activeElement;
    if (event.shiftKey && (active === first || active === panel.current)) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && active === last) {
      event.preventDefault();
      first.focus();
    }
  }

  const content = (
    <>
      <div className="flex items-start justify-between gap-4 border-b border-gray-200 px-5 py-3.5">
        <div className="min-w-0">
          <h2 id={titleId} className="text-base font-semibold text-gray-950 break-words">
            {title}
          </h2>
          {description && (
            <div id={descriptionId} className="mt-0.5 text-sm text-gray-500">
              {description}
            </div>
          )}
        </div>
        <IconButton label="Close" onClick={onClose} disabled={busy}>
          <Icon name="close" />
        </IconButton>
      </div>
      <div data-dialog-body className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
        {children}
      </div>
      {footer && <div className="flex flex-wrap justify-end gap-2 border-t border-gray-200 px-5 py-3">{footer}</div>}
    </>
  );

  return (
    <div className="fixed inset-0 z-[1000] flex items-center justify-center bg-black/40 p-4 animate-[fadeIn_0.12s_ease]">
      <div
        ref={panel}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={description ? descriptionId : undefined}
        tabIndex={-1}
        onKeyDown={handleKeyDown}
        className={`flex max-h-full w-full flex-col rounded-lg bg-white shadow-xl ${WIDTHS[width]}`}
      >
        {onSubmit ? (
          <form
            noValidate
            className="flex min-h-0 flex-1 flex-col"
            onSubmit={(event) => {
              event.preventDefault();
              event.stopPropagation();
              if (!busy) onSubmit();
            }}
          >
            {content}
          </form>
        ) : (
          content
        )}
      </div>
    </div>
  );
}
