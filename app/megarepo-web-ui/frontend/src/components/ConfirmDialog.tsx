import { useState, type ReactNode } from 'react';
import Button from './Button';
import Dialog from './Dialog';
import { Field, TextInput } from './Field';

interface ConfirmDialogProps {
  open: boolean;
  title: string;
  message: ReactNode;
  /** Names the action: "Delete repository", not "OK". */
  confirmLabel?: string;
  cancelLabel?: string;
  variant?: 'danger' | 'primary';
  /** Has to be typed first. For what cannot be undone and affects others. */
  phrase?: string;
  /** The buttons are locked until the returned promise is settled. */
  onConfirm: () => unknown;
  onCancel: () => void;
}

export default function ConfirmDialog({ open, ...props }: ConfirmDialogProps) {
  // Mounted anew each time, so what was typed for one item is not there for the next.
  return open ? <OpenConfirmDialog {...props} /> : null;
}

function OpenConfirmDialog({
  title,
  message,
  confirmLabel = 'Confirm',
  cancelLabel = 'Cancel',
  variant = 'danger',
  phrase,
  onConfirm,
  onCancel,
}: Omit<ConfirmDialogProps, 'open'>) {
  const [busy, setBusy] = useState(false);
  const [typed, setTyped] = useState('');
  const [phraseError, setPhraseError] = useState<string | null>(null);

  async function confirm() {
    if (phrase && typed.trim() !== phrase) {
      setPhraseError(`Type ${phrase} exactly as shown.`);
      return;
    }
    setBusy(true);
    try {
      await onConfirm();
    } finally {
      setBusy(false);
    }
  }

  return (
    <Dialog
      title={title}
      width="sm"
      busy={busy}
      onClose={onCancel}
      onSubmit={() => void confirm()}
      footer={
        <>
          {/* The harmless answer has the focus, unless there is something to type. */}
          <Button onClick={onCancel} disabled={busy} data-autofocus={phrase ? undefined : true}>
            {cancelLabel}
          </Button>
          <Button type="submit" variant={variant === 'danger' ? 'dangerSolid' : 'primary'} busy={busy}>
            {confirmLabel}
          </Button>
        </>
      }
    >
      <div className="space-y-3 text-sm leading-relaxed text-gray-700">{message}</div>
      {phrase && (
        <div className="mt-4">
          <Field
            label={
              <>
                Type <code className="rounded bg-gray-100 px-1 py-0.5 font-mono">{phrase}</code> to confirm
              </>
            }
            error={phraseError}
          >
            {(field) => (
              <TextInput
                {...field}
                value={typed}
                autoComplete="off"
                onChange={(event) => {
                  setTyped(event.target.value);
                  setPhraseError(null);
                }}
              />
            )}
          </Field>
        </div>
      )}
    </Dialog>
  );
}
