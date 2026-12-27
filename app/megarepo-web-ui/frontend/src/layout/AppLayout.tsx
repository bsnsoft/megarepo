import { Suspense, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Outlet, useLocation, useNavigationType } from 'react-router-dom';
import ErrorBoundary from '../components/ErrorBoundary';
import LoadingSpinner from '../components/LoadingSpinner';
import Sidebar, { navigationTitle } from './Sidebar';
import TopBar from './TopBar';

export default function AppLayout() {
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const { pathname } = useLocation();
  const main = useRef<HTMLElement>(null);

  // Close sidebar on route change (mobile)
  useEffect(() => {
    setSidebarOpen(false);
  }, [pathname]);

  useEffect(() => {
    if (!sidebarOpen) return;
    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') setSidebarOpen(false);
    }
    document.addEventListener('keydown', handleKeyDown);
    return () => document.removeEventListener('keydown', handleKeyDown);
  }, [sidebarOpen]);

  // For pages that do not set a title themselves. Those that do run after this and win.
  useLayoutEffect(() => {
    const title = navigationTitle(pathname);
    document.title = title ? `${title} · MegaRepo` : 'MegaRepo';
  }, [pathname]);

  useScrollPosition(main);

  // The link that was clicked is often gone with the old page, and the focus with it. The next
  // Tab would then start at the top of the navigation again.
  useEffect(() => {
    if (document.activeElement === document.body) main.current?.focus({ preventScroll: true });
  }, [pathname]);

  // Somebody who submits a form with the keyboard is at its end when it is refused. The first
  // field that has to be put right can be far above, and out of sight.
  useEffect(() => {
    function handleSubmit(event: SubmitEvent) {
      const form = event.target as HTMLFormElement;
      setTimeout(() => form.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus());
    }
    document.addEventListener('submit', handleSubmit);
    return () => document.removeEventListener('submit', handleSubmit);
  }, []);

  const toggleSidebar = useCallback(() => setSidebarOpen((open) => !open), []);

  return (
    <div className="flex h-full">
      <a
        href="#content"
        className="sr-only focus:not-sr-only focus:fixed focus:left-3 focus:top-3 focus:z-50 focus:rounded-md focus:bg-white focus:px-3 focus:py-2 focus:text-sm focus:font-medium focus:text-blue-700"
      >
        Skip to content
      </a>

      {/* Mobile overlay backdrop */}
      {sidebarOpen && <div className="fixed inset-0 bg-black/50 z-30 md:hidden" onClick={() => setSidebarOpen(false)} />}

      {/* Out of sight on small screens means out of reach as well: `invisible` takes it out of the tab order. */}
      <div
        id="navigation"
        className={`fixed inset-y-0 left-0 z-40 transition-transform duration-200 ease-in-out md:relative md:visible md:translate-x-0 md:z-auto ${
          sidebarOpen ? 'translate-x-0' : 'invisible -translate-x-full'
        }`}
      >
        <Sidebar />
      </div>

      <div className="flex-1 flex flex-col overflow-hidden min-w-0">
        <TopBar onToggleSidebar={toggleSidebar} sidebarOpen={sidebarOpen} />
        <main ref={main} id="content" tabIndex={-1} className="relative flex-1 overflow-y-auto bg-slate-50">
          <div>
            {/* The key gives every page a fresh start after another one has failed. */}
            <ErrorBoundary key={pathname}>
              <Suspense
                fallback={
                  <div className="py-16">
                    <LoadingSpinner message="Loading page" />
                  </div>
                }
              >
                <Outlet />
              </Suspense>
            </ErrorBoundary>
          </div>
        </main>
      </div>
    </div>
  );
}

/** New pages start at the top. Going back returns to where one was in the list. */
function useScrollPosition(container: React.RefObject<HTMLElement | null>): void {
  const location = useLocation();
  const navigationType = useNavigationType();
  const positions = useRef(new Map<string, number>());
  const pathname = useRef(location.pathname);

  useLayoutEffect(() => {
    const element = container.current;
    if (!element) return;
    const remember = () => positions.current.set(location.key, element.scrollTop);
    element.addEventListener('scroll', remember, { passive: true });

    // A filter that is kept in the address changes the location, but not the page.
    const samePage = pathname.current === location.pathname;
    pathname.current = location.pathname;
    let observer: ResizeObserver | undefined;
    if (!samePage) {
      const target = navigationType === 'POP' ? (positions.current.get(location.key) ?? 0) : 0;
      element.scrollTop = target;
      // The list is not long enough until its data is there.
      if (target > 0 && element.firstElementChild && typeof ResizeObserver !== 'undefined') {
        observer = new ResizeObserver(() => {
          if (element.scrollHeight - element.clientHeight >= target) {
            element.scrollTop = target;
            observer?.disconnect();
          }
        });
        observer.observe(element.firstElementChild);
      }
    }
    return () => {
      element.removeEventListener('scroll', remember);
      observer?.disconnect();
    };
  }, [location, navigationType, container]);
}
