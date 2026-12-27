import { useState } from 'react';
import Button from '../../../components/Button';
import Dialog from '../../../components/Dialog';
import { Field, TextInput } from '../../../components/Field';

export interface ConfirmPrompt {
  title: string;
  body: string;
  /** Exact text the operator has to reproduce; also what the API demands. */
  phrase: string;
  confirmLabel: string;
  onConfirm: (phrase: string) => void;
}

/**
 * A confirmation the operator has to type out.
 *
 * Deliberately heavier than the app's ConfirmDialog, which is right for deleting
 * a thing you are looking at: the consequence is immediate and lands on the
 * person clicking. Arming the firewall — or editing a policy an enforcing
 * repository uses — is the opposite: nothing visibly happens here, and the
 * failure surfaces hours later in somebody else's pipeline. Typing the phrase
 * forces the reader through the sentence describing what will happen, and naming
 * the thing makes arming the wrong row in a list of identical dropdowns
 * impossible rather than merely unlikely.
 *
 * The same phrase is required by the API, so scripts and curl get the same
 * guard; this dialog is the human end of it, not the guard itself. Which is also
 * why the phrase is a prop and not a constant: for the policy writes it is read
 * back out of the server's own rejection (`requiredConfirmationFrom`), so the
 * dialog always asks for what this build actually wants.
 */
export default function ConfirmPhraseDialog({
  prompt,
  busy,
  onCancel,
  onConfirm,
}: {
  prompt: ConfirmPrompt;
  busy: boolean;
  onCancel: () => void;
  onConfirm: (phrase: string) => void;
}) {
  const [typed, setTyped] = useState('');
  const matches = typed.trim() === prompt.phrase;

  return (
    <Dialog
      title={prompt.title}
      busy={busy}
      onClose={onCancel}
      onSubmit={() => {
        if (matches) onConfirm(typed.trim());
      }}
      footer={
        <>
          <Button onClick={onCancel} disabled={busy}>
            Cancel
          </Button>
          <Button type="submit" variant="dangerSolid" disabled={!matches} busy={busy}>
            {prompt.confirmLabel}
          </Button>
        </>
      }
    >
      <p className="mb-4 text-sm leading-relaxed text-gray-700">{prompt.body}</p>
      <Field
        label={
          <>
            Type <code className="rounded bg-gray-100 px-1 py-0.5 font-mono">{prompt.phrase}</code> to continue.
          </>
        }
      >
        {(field) => (
          <TextInput
            {...field}
            className="w-full font-mono"
            autoComplete="off"
            value={typed}
            onChange={(event) => setTyped(event.target.value)}
          />
        )}
      </Field>
    </Dialog>
  );
}
