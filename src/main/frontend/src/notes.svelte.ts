// The active sheet's notes, newest first: each with the sheet's today when it was added and who
// added it. Shown as of a date, only the notes added while the sheet's today was on or before it.
// Re-read with the sheet whenever it is loaded (session.svelte.ts).
import { getJson, postJson } from './api/http';

export type Note = { id: number; date: string; user: string; text: string };

export const notes = $state<{ sheet: string | null; list: Note[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/notes`;
}

/** The sheet's notes as the store holds them (as of the screen's date, when it has one). */
export function fetchNotes(sheet: string): Promise<Note[]> {
  return getJson<Note[]>(base(sheet));
}

/** Shows a sheet's notes, read with {@link fetchNotes}. */
export function showNotes(sheet: string, list: Note[]): void {
  notes.sheet = sheet;
  notes.list = list;
}

/** Adds a note to the sheet; a blank one is refused. */
export async function addNote(sheet: string, text: string): Promise<void> {
  const n = await postJson<Note>(base(sheet), { text });
  if (notes.sheet === sheet) notes.list = [n, ...notes.list];
}
