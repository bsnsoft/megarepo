import { useState, useEffect, useMemo } from 'react';
import { NavLink, useLocation } from 'react-router-dom';
import { api } from '../api/client';
import { useAuth, ADMIN_ROLE } from '../auth/AuthContext';
import { isAdminOnlyRoute } from '../auth/adminAreas';
import type { LicenseStatus, StatusCheck } from '../types/api';

interface SidebarLink {
  to: string;
  icon: string;
  label: string;
  end?: boolean;
}

interface SidebarSection {
  label: string;
  children: SidebarLink[];
}

const browseLinks = [
  { to: '/', icon: 'grid', label: 'Dashboard' },
  { to: '/browse', icon: 'folder', label: 'Browse' },
  { to: '/search', icon: 'search', label: 'Search' },
  { to: '/upload', icon: 'upload', label: 'Upload' },
];

const adminSections: SidebarSection[] = [
  {
    label: 'Repository',
    children: [
      { to: '/admin/repositories', icon: 'database', label: 'Repositories' },
      { to: '/admin/blobstores', icon: 'hard-drive', label: 'Blob Stores' },
      { to: '/admin/cleanup', icon: 'trash', label: 'Cleanup Policies' },
      { to: '/admin/routing-rules', icon: 'shuffle', label: 'Routing Rules' },
    ],
  },
  {
    label: 'Security',
    children: [
      { to: '/admin/users', icon: 'users', label: 'Users' },
      { to: '/admin/roles', icon: 'shield', label: 'Roles' },
      { to: '/admin/repository-permissions', icon: 'key', label: 'Repository Permissions' },
      { to: '/admin/ldap', icon: 'server', label: 'LDAP' },
      { to: '/admin/ssl', icon: 'lock', label: 'SSL Certificates' },
      { to: '/admin/anonymous', icon: 'eye', label: 'Anonymous Access' },
      // `end`, or the overview stays highlighted on every firewall sub-page.
      { to: '/admin/firewall', icon: 'shield-check', label: 'Repository Firewall', end: true },
      { to: '/admin/firewall/quarantine', icon: 'pause-circle', label: 'Quarantine' },
      { to: '/admin/firewall/policies', icon: 'clipboard-list', label: 'Firewall Policies' },
      { to: '/admin/firewall/exemptions', icon: 'unlock', label: 'Exemptions' },
      { to: '/admin/nvd-firewall', icon: 'shield-alert', label: 'NVD Firewall' },
    ],
  },
  {
    label: 'System',
    children: [
      { to: '/admin/status', icon: 'activity', label: 'Status' },
      { to: '/admin/tasks', icon: 'clock', label: 'Tasks' },
      { to: '/admin/http-proxy', icon: 'globe', label: 'HTTP' },
      { to: '/admin/audit', icon: 'file-text', label: 'Audit Log' },
      { to: '/admin/missing-content', icon: 'file-missing', label: 'Missing Content' },
      { to: '/admin/license', icon: 'key', label: 'License' },
    ],
  },
];

function SidebarIcon({ name }: { name: string }) {
  const paths: Record<string, string> = {
    'grid': 'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
    'folder': 'M3 7v10a2 2 0 002 2h14a2 2 0 002-2V9a2 2 0 00-2-2h-6l-2-2H5a2 2 0 00-2 2z',
    'file-missing': 'M14 2H6v20h12V6zM14 2v4h4M10 12l4 4m0-4l-4 4',
    'search': 'M21 21l-6-6m2-5a7 7 0 11-14 0 7 7 0 0114 0z',
    'upload': 'M4 16v1a3 3 0 003 3h10a3 3 0 003-3v-1m-4-8l-4-4m0 0L8 8m4-4v12',
    'database': 'M4 7v10c0 2.21 3.582 4 8 4s8-1.79 8-4V7M4 7c0 2.21 3.582 4 8 4s8-1.79 8-4M4 7c0-2.21 3.582-4 8-4s8 1.79 8 4m0 5c0 2.21-3.582 4-8 4s-8-1.79-8-4',
    'hard-drive': 'M2 17h20M2 17a2 2 0 01-2-2V5a2 2 0 012-2h20a2 2 0 012 2v10a2 2 0 01-2 2M2 17v2a2 2 0 002 2h16a2 2 0 002-2v-2M6 19h.01M10 19h.01',
    'trash': 'M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16',
    'users': 'M17 20h5v-2a3 3 0 00-5.356-1.857M17 20H7m10 0v-2c0-.656-.126-1.283-.356-1.857M7 20H2v-2a3 3 0 015.356-1.857M7 20v-2c0-.656.126-1.283.356-1.857m0 0a5.002 5.002 0 019.288 0M15 7a3 3 0 11-6 0 3 3 0 016 0zm6 3a2 2 0 11-4 0 2 2 0 014 0zM7 10a2 2 0 11-4 0 2 2 0 014 0z',
    'shield': 'M9 12l2 2 4-4m5.618-4.016A11.955 11.955 0 0112 2.944a11.955 11.955 0 01-8.618 3.04A12.02 12.02 0 003 9c0 5.591 3.824 10.29 9 11.622 5.176-1.332 9-6.03 9-11.622 0-1.042-.133-2.052-.382-3.016z',
    'server': 'M5 12H3m18 0h-2M5 12a2 2 0 01-2-2V6a2 2 0 012-2h14a2 2 0 012 2v4a2 2 0 01-2 2M5 12a2 2 0 00-2 2v4a2 2 0 002 2h14a2 2 0 002-2v-4a2 2 0 00-2-2m-7-4h.01M17 16h.01',
    'lock': 'M12 15v2m-6 4h12a2 2 0 002-2v-6a2 2 0 00-2-2H6a2 2 0 00-2 2v6a2 2 0 002 2zm10-10V7a4 4 0 00-8 0v4h8z',
    'eye': 'M15 12a3 3 0 11-6 0 3 3 0 016 0z M2.458 12C3.732 7.943 7.523 5 12 5c4.478 0 8.268 2.943 9.542 7-1.274 4.057-5.064 7-9.542 7-4.477 0-8.268-2.943-9.542-7z',
    'activity': 'M22 12h-4l-3 9L9 3l-3 9H2',
    'clock': 'M12 8v4l3 3m6-3a9 9 0 11-18 0 9 9 0 0118 0z',
    'file-text': 'M9 12h6m-6 4h6m2 5H7a2 2 0 01-2-2V5a2 2 0 012-2h5.586a1 1 0 01.707.293l5.414 5.414a1 1 0 01.293.707V19a2 2 0 01-2 2z',
    'shuffle': 'M8 7h12m0 0l-4-4m4 4l-4 4m0 6H4m0 0l4 4m-4-4l4-4',
    'key': 'M15 7a2 2 0 012 2m4 0a6 6 0 01-7.743 5.743L11 17H9v2H7v2H4a1 1 0 01-1-1v-2.586a1 1 0 01.293-.707l5.964-5.964A6 6 0 1121 9z',
    'globe': 'M21 12a9 9 0 11-18 0 9 9 0 0118 0zM3.6 9h16.8M3.6 15h16.8M12 3a15 15 0 010 18M12 3a15 15 0 000 18',
    'shield-alert': 'M12 2l8.618 3.04A12.02 12.02 0 0121 9c0 5.591-3.824 10.29-9 11.622C6.824 19.29 3 14.591 3 9c0-1.042.133-2.052.382-3.016L12 2zM12 8v4m0 4h.01',
    'shield-check': 'M12 2l8.618 3.04A12.02 12.02 0 0121 9c0 5.591-3.824 10.29-9 11.622C6.824 19.29 3 14.591 3 9c0-1.042.133-2.052.382-3.016L12 2zM9 12l2 2 4-4',
    'pause-circle': 'M10 9v6m4-6v6m7-3a9 9 0 11-18 0 9 9 0 0118 0z',
    'clipboard-list': 'M9 5H7a2 2 0 00-2 2v12a2 2 0 002 2h10a2 2 0 002-2V7a2 2 0 00-2-2h-2M9 5a2 2 0 002 2h2a2 2 0 002-2M9 5a2 2 0 012-2h2a2 2 0 012 2m-6 9h6m-6 4h6',
    'unlock': 'M12 15v2m-6 4h12a2 2 0 002-2v-6a2 2 0 00-2-2H6a2 2 0 00-2 2v6a2 2 0 002 2zm10-10V7a4 4 0 00-8 0',
    'user': 'M16 7a4 4 0 11-8 0 4 4 0 018 0zM12 14a7 7 0 00-7 7h14a7 7 0 00-7-7z',
    'sign-out': 'M17 16l4-4m0 0l-4-4m4 4H7m6 4v1a3 3 0 01-3 3H6a3 3 0 01-3-3V7a3 3 0 013-3h4a3 3 0 013 3v1',
  };
  return (
    <svg aria-hidden="true" className="w-[17px] h-[17px] shrink-0" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round">
      <path d={paths[name] || 'M12 12h.01'} />
    </svg>
  );
}

const OPEN_SECTIONS_KEY = 'megarepo.navigation';

function readOpenSections(): Record<string, boolean> {
  try {
    return JSON.parse(localStorage.getItem(OPEN_SECTIONS_KEY) ?? '{}') as Record<string, boolean>;
  } catch {
    return {};
  }
}

const linkClass = (indent: string) => ({ isActive }: { isActive: boolean }) =>
  `flex items-center gap-2.5 ${indent} pr-2 py-1.5 text-sm font-medium transition-colors duration-150 border-l-[3px] ${
    isActive
      ? 'bg-slate-800 text-white border-l-blue-500'
      : 'border-l-transparent text-slate-300 hover:bg-white/5 hover:text-white'
  }`;

function CollapsibleSection({ section }: { section: SidebarSection }) {
  const { pathname } = useLocation();
  // startsWith, not equality: the firewall entries have sub-routes (a policy
  // editor at /admin/firewall/policies/:id), and a section that collapses the
  // moment you open one of its pages loses the operator their place.
  const isChildActive = section.children.some((c) => pathname.startsWith(c.to));
  const [open, setOpen] = useState(() => isChildActive || readOpenSections()[section.label] === true);
  const id = `navigation-${section.label.toLowerCase()}`;

  // A page can also be reached from elsewhere, by a link on the dashboard for instance.
  useEffect(() => {
    if (isChildActive) setOpen(true);
  }, [isChildActive]);

  function toggle() {
    setOpen(!open);
    localStorage.setItem(OPEN_SECTIONS_KEY, JSON.stringify({ ...readOpenSections(), [section.label]: !open }));
  }

  return (
    <div>
      <button
        type="button"
        aria-expanded={open}
        aria-controls={id}
        className="flex items-center gap-1.5 w-full bg-transparent border-none px-5 py-1.5 text-[11px] font-semibold uppercase tracking-widest text-slate-400 cursor-pointer transition-colors duration-150 hover:text-white"
        onClick={toggle}
      >
        <svg
          className={`w-3 h-3 shrink-0 transition-transform duration-150 ${open ? 'rotate-90' : ''}`}
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="2"
          strokeLinecap="round"
          strokeLinejoin="round"
          aria-hidden="true"
        >
          <path d="M9 18l6-6-6-6" />
        </svg>
        {section.label}
      </button>
      <div id={id} className="pb-1" hidden={!open}>
        {section.children.map((link) => (
          <NavLink key={link.to} to={link.to} end={link.end} className={linkClass('pl-8')}>
            <SidebarIcon name={link.icon} />
            <span>{link.label}</span>
          </NavLink>
        ))}
      </div>
    </div>
  );
}

/** The name the navigation has for the page at this path, or for the one above it. */
export function navigationTitle(pathname: string): string | null {
  if (pathname === '/account') return 'Account';
  const links = [...browseLinks, ...adminSections.flatMap((section) => section.children)];
  const matching = links.filter(({ to }) => pathname === to || (to !== '/' && pathname.startsWith(`${to}/`)));
  return matching.sort((a, b) => b.to.length - a.to.length)[0]?.label ?? null;
}

/**
 * Drops the entries this session cannot use, and then any section left empty.
 *
 * Which entries those are comes from `adminAreas`, the same list the route
 * guard uses. Filtering here is a courtesy — nothing is protected by a link
 * being absent — but it is the difference between a navigation that works and
 * one where two thirds of it answers "You don't have permission".
 */
function visibleSections(sections: SidebarSection[], isAdmin: boolean): SidebarSection[] {
  if (isAdmin) {
    return sections;
  }
  return sections
    .map((section) => ({
      ...section,
      children: section.children.filter((link) => !isAdminOnlyRoute(link.to)),
    }))
    .filter((section) => section.children.length > 0);
}

export default function Sidebar() {
  const [license, setLicense] = useState<LicenseStatus | null>(null);
  const [version, setVersion] = useState<string | null>(null);
  const { hasRole } = useAuth();
  const isAdmin = hasRole(ADMIN_ROLE);
  const sections = useMemo(() => visibleSections(adminSections, isAdmin), [isAdmin]);

  useEffect(() => {
    // The licence banner below is read by every logged-in user, administrator
    // or not: GET /api/v1/system/license is deliberately not an admin endpoint,
    // and blanking the banner for non-administrators would hide the edition and
    // the seat warning from exactly the people who run into the seat limit.
    api.get<LicenseStatus>('/system/license').then(setLicense).catch(() => {});
    api.get<StatusCheck>('/status/check').then((data) => setVersion(data.version)).catch(() => {});
  }, []);

  return (
    <aside className="w-60 min-w-60 h-full bg-slate-900 text-slate-400 flex flex-col overflow-y-auto border-r border-white/5">
      {/* Logo area */}
      <div className="px-4 py-4 border-b border-white/10 flex items-center gap-3">
        <img src="/icon.png" width="32" height="32" alt="" className="rounded-lg" />
        <div>
          <div className="text-[17px] font-bold text-white tracking-tight leading-tight">MegaRepo</div>
          <span className="text-[11px] text-slate-400 block mt-0.5">BSNSoft Solutions GmbH</span>
          <span className="text-[11px] text-slate-400 block">
            {license?.licensed ? `Licensed to ${license.company}` : 'Community Edition'}
          </span>
        </div>
      </div>

      {/* Navigation */}
      <nav aria-label="Main" className="flex-1 py-2">
        <div className="px-5 pt-2 pb-1.5 text-[11px] font-semibold uppercase tracking-widest text-slate-400">Browse</div>
        {browseLinks.map((link) => (
          <NavLink
            key={link.to}
            to={link.to}
            end={link.to === '/'}
            className={linkClass('pl-4')}
          >
            <SidebarIcon name={link.icon} />
            <span>{link.label}</span>
          </NavLink>
        ))}

        {sections.length > 0 && (
          <>
            <div className="px-5 pt-4 pb-1.5 text-[11px] font-semibold uppercase tracking-widest text-slate-400">Administration</div>
            {sections.map((section) => (
              <CollapsibleSection key={section.label} section={section} />
            ))}
          </>
        )}
      </nav>

      {/* Version badge */}
      <div className="px-5 py-3 border-t border-white/10 text-[11px] text-slate-400">
        <div>{version ? `Version ${version}` : ''}</div>
        <a href="mailto:ticket@bsnsoft.de" className="block mt-1 text-slate-400 hover:text-white transition-colors">
          Support: ticket@bsnsoft.de
        </a>
      </div>
    </aside>
  );
}
