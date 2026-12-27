import { useEffect, useId, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext';
import { IconButton } from '../components/Button';
import Icon from '../components/Icon';
import { fetchHealth } from '../lib/health';

const HEALTH_INTERVAL_MS = 30_000;

interface TopBarProps {
  onToggleSidebar: () => void;
  sidebarOpen: boolean;
}

type HealthState = 'UP' | 'DOWN' | 'UNREACHABLE' | 'UNKNOWN';

const HEALTH: Record<Exclude<HealthState, 'UNKNOWN'>, { label: string; dot: string }> = {
  UP: { label: 'System OK', dot: 'bg-emerald-600' },
  DOWN: { label: 'System problem', dot: 'bg-red-600' },
  UNREACHABLE: { label: 'Server unreachable', dot: 'bg-red-600' },
};

function useHealth(): HealthState {
  const [state, setState] = useState<HealthState>('UNKNOWN');
  useEffect(() => {
    let active = true;
    const check = () =>
      fetchHealth()
        .then((health): HealthState => (health === null ? 'UNKNOWN' : health.status === 'UP' ? 'UP' : 'DOWN'))
        .catch((): HealthState => 'UNREACHABLE')
        .then((next) => active && setState(next));
    void check();
    const interval = window.setInterval(() => void check(), HEALTH_INTERVAL_MS);
    return () => {
      active = false;
      window.clearInterval(interval);
    };
  }, []);
  return state;
}

export default function TopBar({ onToggleSidebar, sidebarOpen }: TopBarProps) {
  const navigate = useNavigate();
  const search = useRef<HTMLInputElement>(null);
  const [query, setQuery] = useState('');
  const health = useHealth();

  // "/" jumps to the search, as on GitHub and in most developer tools.
  useEffect(() => {
    function handleKeyDown(event: globalThis.KeyboardEvent) {
      const target = event.target as HTMLElement;
      const typing = target.closest?.('input, textarea, select, [contenteditable], [role="dialog"]');
      if (event.key === '/' && !typing && !event.ctrlKey && !event.metaKey && !event.altKey) {
        event.preventDefault();
        search.current?.focus();
      }
    }
    document.addEventListener('keydown', handleKeyDown);
    return () => document.removeEventListener('keydown', handleKeyDown);
  }, []);

  function handleSearch(event: FormEvent) {
    event.preventDefault();
    const trimmed = query.trim();
    if (trimmed) {
      navigate(`/search?q=${encodeURIComponent(trimmed)}`);
      setQuery('');
    }
  }

  return (
    <header className="h-12 bg-white border-b border-gray-200 px-3 sm:px-6 flex items-center gap-3 shrink-0">
      <IconButton
        label="Navigation"
        aria-expanded={sidebarOpen}
        aria-controls="navigation"
        className="h-9 w-9 md:hidden"
        onClick={onToggleSidebar}
      >
        <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true">
          <path d="M3 6h18M3 12h18M3 18h18" />
        </svg>
      </IconButton>

      <form role="search" className="flex-1 max-w-lg" onSubmit={handleSearch}>
        <div className="relative">
          <Icon name="search" size={15} className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-gray-500" />
          <input
            ref={search}
            type="search"
            aria-label="Search all repositories"
            placeholder="Search all repositories  ( / )"
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            className="w-full rounded-md border border-field bg-white py-1.5 pl-8 pr-2 text-sm text-gray-900"
          />
        </div>
      </form>

      <div className="flex items-center gap-2 sm:gap-4 ml-auto">
        {health !== 'UNKNOWN' && (
          <Link
            to="/admin/status"
            className="flex items-center gap-1.5 rounded px-1 text-xs text-gray-600 hover:text-gray-900 hover:underline"
          >
            <span className={`inline-block w-2 h-2 rounded-full ${HEALTH[health].dot}`} />
            <span className={health === 'UP' ? 'sr-only sm:not-sr-only' : 'font-semibold text-red-700'}>
              {HEALTH[health].label}
            </span>
          </Link>
        )}
        <UserMenu />
      </div>
    </header>
  );
}

function UserMenu() {
  const { user, logout } = useAuth();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const container = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const id = useId();

  useEffect(() => {
    if (!open) return;
    container.current?.querySelector<HTMLElement>('[role="menuitem"]')?.focus();
    function handleClickOutside(event: MouseEvent) {
      if (!container.current?.contains(event.target as Node)) setOpen(false);
    }
    document.addEventListener('mousedown', handleClickOutside);
    return () => document.removeEventListener('mousedown', handleClickOutside);
  }, [open]);

  function handleKeyDown(event: KeyboardEvent) {
    if (!open) return;
    if (event.key === 'Escape') {
      setOpen(false);
      button.current?.focus();
    } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      const items = [...(container.current?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? [])];
      const step = event.key === 'ArrowDown' ? 1 : -1;
      const next = items.indexOf(document.activeElement as HTMLElement) + step;
      items[(next + items.length) % items.length]?.focus();
    } else if (event.key === 'Tab') {
      setOpen(false);
    }
  }

  const itemClass = 'block w-full px-4 py-2 text-left text-sm text-gray-700 hover:bg-gray-50 focus:bg-gray-50';

  return (
    <div className="relative" ref={container} onKeyDown={handleKeyDown}>
      <button
        ref={button}
        type="button"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={id}
        className="flex items-center gap-2 px-1.5 py-1 rounded-md text-sm text-gray-800 hover:bg-gray-100"
        onClick={() => setOpen(!open)}
      >
        <span aria-hidden="true" className="w-7 h-7 rounded-full bg-blue-600 text-white flex items-center justify-center text-xs font-bold shrink-0">
          {user?.username?.[0]?.toUpperCase() ?? '?'}
        </span>
        <span className="font-medium sr-only sm:not-sr-only">{user?.username || 'Unknown user'}</span>
        <Icon name="chevronDown" size={12} className="hidden sm:block text-gray-500" />
      </button>

      {open && (
        <div
          id={id}
          role="menu"
          className="absolute top-[calc(100%+4px)] right-0 bg-white border border-gray-200 rounded-lg shadow-md min-w-44 py-1 z-50"
        >
          <button
            type="button"
            role="menuitem"
            className={itemClass}
            onClick={() => {
              setOpen(false);
              navigate('/account');
            }}
          >
            Account settings
          </button>
          <button
            type="button"
            role="menuitem"
            className={itemClass}
            onClick={() => {
              setOpen(false);
              logout();
              navigate('/login');
            }}
          >
            Sign out
          </button>
        </div>
      )}
    </div>
  );
}
