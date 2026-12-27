import { lazy, type ComponentType } from 'react';

const RELOADED = 'megarepo.reloaded-for-page';

/**
 * A page that is only downloaded when it is opened.
 *
 * After an upgrade, a tab that is still open asks for files of the old version, which are gone.
 * Loading the application again gets the new ones. It is tried once: if that does not help, the
 * server or the connection has a problem, and the error is shown.
 */
export function lazyPage(load: () => Promise<{ default: ComponentType }>) {
  return lazy(async () => {
    try {
      const page = await load();
      sessionStorage.removeItem(RELOADED);
      return page;
    } catch (error) {
      if (sessionStorage.getItem(RELOADED)) {
        sessionStorage.removeItem(RELOADED);
        throw error;
      }
      sessionStorage.setItem(RELOADED, 'true');
      window.location.reload();
      // Nothing to show until the reload takes over.
      return new Promise<never>(() => {});
    }
  });
}
