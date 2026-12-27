import { useState } from 'react';
import Button from '../../../components/Button';
import Dialog from '../../../components/Dialog';
import { controlClass, Field } from '../../../components/Field';
import Notice from '../../../components/Notice';

export interface NotePrompt {
  title: string;
  body: string;
  /** Label above the note field. */
  noteLabel: string;
  confirmLabel: string;
  variant: 'danger' | 'primary';
  /** Server-side `@NotBlank` on release/block; optional on exemption decisions. */
  required: boolean;
  placeholder?: string;
  onConfirm: (note: string) => void;
}

/**
 * The dialog behind every firewall decision that ends up in an audit trail.
 *
 * Releasing a held component and blocking one are both overrides of an automatic
 * decision, and the entry keeps `decidedBy` and `decisionReason` forever. The
 * note is mandatory server-side, and it is mandatory here for the same reason it
 * is there: six weeks later the only question anyone asks about a released
 * component is *why*, and "released by admin" does not answer it.
 *
 * `required` is false for exemption decisions, where the API accepts a bare
 * decision — the field stays, because a habit of writing one is worth more than
 * the validation.
 */
export default function NoteDialog({
  prompt,
  busy,
  error,
  onCancel,
}: {
  prompt: NotePrompt;
  busy: boolean;
  /** A rejection from the server, shown in place rather than as a toast. */
  error?: string | null;
  onCancel: () => void;
}) {
  const [note, setNote] = useState('');
  const blank = note.trim().length === 0;
  const incomplete = prompt.required && blank;

  return (
    <Dialog
      title={prompt.title}
      busy={busy}
      onClose={onCancel}
      onSubmit={() => {
        if (!incomplete) prompt.onConfirm(note.trim());
      }}
      footer={
        <>
          <Button onClick={onCancel} disabled={busy}>
            Cancel
          </Button>
          <Button
            type="submit"
            variant={prompt.variant === 'danger' ? 'dangerSolid' : 'primary'}
            disabled={incomplete}
            busy={busy}
          >
            {prompt.confirmLabel}
          </Button>
        </>
      }
    >
      <p className="mb-4 text-sm leading-relaxed text-gray-700">{prompt.body}</p>
      <Field
        label={prompt.noteLabel}
        optional={!prompt.required}
        hint="Kept with the entry. It is what an auditor reads instead of asking you."
      >
        {(field) => (
          <textarea
            {...field}
            rows={3}
            value={note}
            placeholder={prompt.placeholder}
            onChange={(event) => setNote(event.target.value)}
            className={`${controlClass()} w-full`}
          />
        )}
      </Field>
      {error && (
        <Notice tone="danger" className="mt-4">
          {error}
        </Notice>
      )}
    </Dialog>
  );
}
