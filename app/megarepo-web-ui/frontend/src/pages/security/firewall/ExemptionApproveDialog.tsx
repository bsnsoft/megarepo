import { useState } from 'react';
import Button from '../../../components/Button';
import Dialog from '../../../components/Dialog';
import { controlClass, Field, TextInput } from '../../../components/Field';
import Notice from '../../../components/Notice';
import type { FirewallExemption } from '../../../types/firewall';
import { formatSpan, fromLocalInputValue, isoFromNowSeconds, toLocalInputValue } from './format';

/**
 * Approving an exemption — which is to say, deciding how long the firewall will
 * be told to ignore something.
 *
 * The expiry is the whole point of the dialog. An exemption without one is a
 * permanent hole punched in the policy by somebody who was in a hurry on a
 * Tuesday, and the reason `megarepo.firewall.exemption.default-validity` exists
 * is so that the easy path is the bounded one. So the field is pre-filled from
 * the instance's default validity, the maximum is enforced before the request
 * leaves the browser (the server enforces it too, with a 400), and clearing the
 * field is possible but has to be done deliberately and says what it means.
 */
export default function ExemptionApproveDialog({
  exemption,
  defaultValiditySeconds,
  maxValiditySeconds,
  busy,
  error,
  onCancel,
  onConfirm,
}: {
  exemption: FirewallExemption;
  defaultValiditySeconds: number | null;
  maxValiditySeconds: number | null;
  busy: boolean;
  error?: string | null;
  onCancel: () => void;
  onConfirm: (expiresAt: string | null, note: string) => void;
}) {
  const [expiry, setExpiry] = useState<string>(() => {
    if (exemption.expiresAt) {
      return toLocalInputValue(exemption.expiresAt);
    }
    if (defaultValiditySeconds != null && defaultValiditySeconds > 0) {
      return toLocalInputValue(isoFromNowSeconds(defaultValiditySeconds));
    }
    return '';
  });
  const [note, setNote] = useState('');

  const iso = fromLocalInputValue(expiry);
  const beyondMax =
    iso != null &&
    maxValiditySeconds != null &&
    maxValiditySeconds > 0 &&
    new Date(iso).getTime() - Date.now() > maxValiditySeconds * 1000;

  const maxHint =
    maxValiditySeconds != null && maxValiditySeconds > 0
      ? `at most ${formatSpan(maxValiditySeconds * 1000)} from now`
      : null;

  return (
    <Dialog
      title="Approve exemption"
      busy={busy}
      onClose={onCancel}
      onSubmit={() => {
        if (!beyondMax) onConfirm(iso, note.trim());
      }}
      footer={
        <>
          <Button onClick={onCancel} disabled={busy}>
            Cancel
          </Button>
          <Button type="submit" variant="primary" disabled={beyondMax} busy={busy}>
            Approve
          </Button>
        </>
      }
    >
      <p className="mb-3 break-all font-mono text-xs text-gray-700">{exemption.componentKey}</p>
      <p className="mb-4 text-sm leading-relaxed text-gray-700">
        While this is approved, the rules it covers stop refusing this component. The exemption is recorded on every
        download it lets through.
      </p>
      <Field
        label="Expires"
        className="mb-4"
        error={beyondMax ? `Longer than the instance allows (${maxHint}). The server will refuse it.` : null}
        hint={
          expiry === ''
            ? 'No expiry: this exemption never lapses and has to be revoked by hand.'
            : `Pre-filled from the instance default${maxHint ? `, ${maxHint}` : ''}. Shorten it if you can.`
        }
      >
        {(field) => (
          <TextInput
            {...field}
            type="datetime-local"
            className="w-auto"
            value={expiry}
            disabled={busy}
            onChange={(event) => setExpiry(event.target.value)}
          />
        )}
      </Field>
      <Field label="Decision note" optional>
        {(field) => (
          <textarea
            {...field}
            rows={3}
            value={note}
            disabled={busy}
            placeholder="What was checked, and what has to happen before it expires"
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
