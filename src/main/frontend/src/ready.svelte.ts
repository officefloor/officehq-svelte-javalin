/**
 * Resolves once `check` holds, re-checking it whenever the reactive state it reads changes. An
 * export awaits it so it is written from the figures the screen has finished loading (a screen
 * switched to an as-of date re-reads everything before it shows those figures).
 */
export function until(check: () => boolean): Promise<void> {
  return new Promise((resolve) => {
    const stop = $effect.root(() => {
      $effect(() => {
        if (check()) {
          resolve();
          queueMicrotask(() => stop());
        }
      });
    });
  });
}
