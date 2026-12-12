// The active sheet's notes, newest first: each with the sheet's today when it was added and who
// added it. Under an as-of date, only those added while the sheet's today was on or before it.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';

export interface Note {
  id: number;
  date: string;
  user: string;
  text: string;
}

export const notes = $state({ sheet: '', list: [] as Note[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/notes`;
}

export function fetchNotes(sheet: string): Promise<Note[]> {
  return getJson<Note[]>(base(sheet));
}

/** Add a note; rejects when refused (blank, a viewer, an archived sheet, or as of a date). */
export async function addNote(text: string): Promise<void> {
  const sheet = notes.sheet;
  const added = await postJson<Note>(base(sheet), { text });
  if (notes.sheet === sheet && !notes.list.some((n) => n.id === added.id)) notes.list.unshift(added);
}
