import type { InputHTMLAttributes } from 'react';
import { controlClass } from './Field';
import Icon from './Icon';

/** `label` names the field for screen readers; sighted users see the placeholder and the symbol. */
export default function SearchInput({
  label,
  className = '',
  ...rest
}: Omit<InputHTMLAttributes<HTMLInputElement>, 'type' | 'aria-label'> & { label: string }) {
  return (
    <div className={`relative ${className}`}>
      <Icon name="search" size={15} className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-gray-500" />
      <input type="search" aria-label={label} placeholder={label} className={`${controlClass()} w-full pl-8`} {...rest} />
    </div>
  );
}
