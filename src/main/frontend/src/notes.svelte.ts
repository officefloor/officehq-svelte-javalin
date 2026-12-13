// The notes of the active sheet, newest first. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type Note = { id: number; date: string; user: string; text: string };

export const notes = $state({ sheet: '', list: [] as Note[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/notes`;
}

/** Re-read the notes of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadNotes(sheet: string): Promise<void> {
  if (notes.sheet !== sheet) {
    notes.sheet = sheet;
    notes.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Note[]>(base(sheet));
  if (session.sheet === sheet) notes.list = list;
}

/** Adds a note to the sheet; the store refuses a blank one. */
export async function addNote(text: string): Promise<void> {
  const sheet = session.sheet;
  const n = await postJson<Note>(base(sheet), { text }, session.user);
  if (session.sheet === sheet && !notes.list.some((x) => x.id === n.id)) {
    notes.list = [n, ...notes.list];
  }
}
