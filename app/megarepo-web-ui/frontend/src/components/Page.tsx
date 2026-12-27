import { useEffect, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import Icon from './Icon';

/** The name of the page comes first: with several tabs open, that is all one can read of it. */
export function useDocumentTitle(title: string | null | undefined): void {
  useEffect(() => {
    if (title) document.title = `${title} · MegaRepo`;
  }, [title]);
}

interface PageProps {
  title: string;
  /** Next to the title, such as format and type of a repository. */
  badges?: ReactNode;
  description?: ReactNode;
  actions?: ReactNode;
  /** The page one level up. */
  back?: { to: string; label: string };
  /** For forms and text: long lines are hard to read, and fields need no more width. */
  narrow?: boolean;
  children: ReactNode;
}

export default function Page({ title, badges, description, actions, back, narrow = false, children }: PageProps) {
  useDocumentTitle(title);
  return (
    <div className={`px-4 py-5 sm:px-6 ${narrow ? 'max-w-4xl' : 'max-w-[1600px]'}`}>
      {back && (
        <Link
          to={back.to}
          className="mb-2 inline-flex items-center gap-1.5 text-sm text-gray-600 hover:text-blue-700 hover:underline"
        >
          <Icon name="arrowLeft" size={14} />
          {back.label}
        </Link>
      )}
      <div className="mb-5 flex flex-wrap items-start justify-between gap-x-4 gap-y-3">
        <div className="min-w-0">
          <h1 className="flex flex-wrap items-center gap-x-2.5 gap-y-1 text-xl font-semibold text-gray-950 break-words">
            <span className="min-w-0 break-words">{title}</span>
            {badges}
          </h1>
          {description && <div className="mt-1 text-sm text-gray-500">{description}</div>}
        </div>
        {actions && <div className="flex flex-wrap gap-2">{actions}</div>}
      </div>
      {children}
    </div>
  );
}

export function Card({
  title,
  description,
  actions,
  children,
  padded = true,
  className = '',
}: {
  title?: ReactNode;
  description?: ReactNode;
  actions?: ReactNode;
  children?: ReactNode;
  /** Off for tables and lists, which bring their own spacing. */
  padded?: boolean;
  className?: string;
}) {
  return (
    <section className={`min-w-0 overflow-hidden rounded-lg border border-gray-200 bg-white ${className}`}>
      {(title || actions) && (
        <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2 border-b border-gray-200 px-4 py-2.5">
          <div className="min-w-0">
            <h2 className="text-sm font-semibold text-gray-900">{title}</h2>
            {description && <p className="mt-0.5 text-xs text-gray-500">{description}</p>}
          </div>
          {actions && <div className="flex flex-wrap gap-2">{actions}</div>}
        </div>
      )}
      <div className={padded ? 'p-4' : ''}>{children}</div>
    </section>
  );
}

/** Label and value, for things that are read and not edited. */
export function Facts({ children }: { children: ReactNode }) {
  return <dl className="grid grid-cols-[max-content_minmax(0,1fr)] gap-x-6 gap-y-2 text-sm">{children}</dl>;
}

export function Fact({ label, children }: { label: string; children: ReactNode }) {
  return (
    <>
      <dt className="text-gray-500">{label}</dt>
      <dd className="min-w-0 break-words text-gray-900">{children}</dd>
    </>
  );
}
