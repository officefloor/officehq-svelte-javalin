// The preview date of this user's screen (YYYY-MM-DD), or null. While it is set, every figure on the screen
// is shown as if the sheet's today were that date, over the sheet's current records: every read asks the
// server for that date (which answers as if it were today, with nothing a change of today does), while every
// change still goes to the sheet at its real today. It belongs to this screen only and is kept when a sheet
// is loaded.
export const preview = $state<{ date: string | null }>({ date: null });

// Setting or clearing the preview re-reads the sheet. Those re-reads run one after another (a press
// made while one runs waits its turn rather than being lost), and anything built from the figures on
// the screen — an export — waits for them, so it is taken on the preview's figures once they are read.
let pending: Promise<void> = Promise.resolve();

/** Run a change of the preview date (and its re-read) after any that is still running. */
export function changePreview(run: () => Promise<void>): Promise<void> {
  const next = pending.then(run, run);
  pending = next.catch(() => undefined);
  return next;
}

/** Resolves once every change of the preview date made so far has been read. */
export function previewSettled(): Promise<void> {
  return pending;
}
