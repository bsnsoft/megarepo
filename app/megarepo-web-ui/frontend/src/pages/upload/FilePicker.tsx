import { useId, useState, type ReactNode } from 'react';
import { buttonClass } from '../../components/Button';
import Icon from '../../components/Icon';

/**
 * Drop files on it, or choose them. The field itself is there all the time, only out of sight,
 * so the keyboard and screen readers can use it like any other.
 */
export default function FilePicker({
  onFiles,
  accept,
  hint,
  error,
  disabled,
}: {
  onFiles: (files: File[]) => void;
  accept?: string;
  hint: ReactNode;
  error?: string | null;
  disabled?: boolean;
}) {
  const id = useId();
  const [over, setOver] = useState(false);
  return (
    <div>
      <div
        onDragOver={(event) => {
          event.preventDefault();
          if (!disabled) setOver(true);
        }}
        onDragLeave={() => setOver(false)}
        onDrop={(event) => {
          event.preventDefault();
          setOver(false);
          if (!disabled && event.dataTransfer.files.length > 0) onFiles([...event.dataTransfer.files]);
        }}
        className={`flex flex-wrap items-center gap-x-4 gap-y-2 rounded-md border border-dashed px-4 py-4 ${
          over ? 'border-blue-600 bg-blue-50' : error ? 'border-red-600' : 'border-field bg-gray-50'
        }`}
      >
        <input
          id={id}
          type="file"
          multiple
          accept={accept}
          disabled={disabled}
          aria-describedby={`${id}-hint${error ? ` ${id}-error` : ''}`}
          className="peer sr-only"
          onChange={(event) => {
            const files = [...(event.target.files ?? [])];
            // The same file can be chosen again after it was removed from the list.
            event.target.value = '';
            if (files.length > 0) onFiles(files);
          }}
        />
        <label
          htmlFor={id}
          className={`${buttonClass()} cursor-pointer peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-blue-600 peer-disabled:cursor-not-allowed peer-disabled:opacity-50`}
        >
          <Icon name="file" size={15} />
          Choose files
        </label>
        <span id={`${id}-hint`} className="text-sm text-gray-600">
          or drop them here. {hint}
        </span>
      </div>
      {error && (
        <p id={`${id}-error`} role="alert" className="mt-1 text-sm text-red-700">
          {error}
        </p>
      )}
    </div>
  );
}
