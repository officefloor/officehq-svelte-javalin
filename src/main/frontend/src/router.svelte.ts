// The client router: the current path, kept in step with the browser's address bar.
//
//   import { router, navigate } from './router.svelte';
//   router.path            // '/' — reactive wherever it is read
//   navigate('/people');   // push a new entry and show that page

export const router = $state({ path: window.location.pathname });

/** Show the page at `path`, adding a browser history entry. */
export function navigate(path: string): void {
  if (path !== router.path) {
    window.history.pushState({}, '', path);
    router.path = path;
  }
}

// Back/forward buttons.
window.addEventListener('popstate', () => {
  router.path = window.location.pathname;
});
