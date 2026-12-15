// The active sheet's notes, newest first: each with the sheet's today when it was added and who added it.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';

export type Note = { id: number; addedOn: string; user: string; text: string };

export const notes = $state<{ sheet: string | null; list: Note[] }>({
  sheet: null,
  list: [],
});

/** Re-read the notes of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadNotes(sheet: string): Promise<void> {
  if (notes.sheet !== sheet) {
    notes.sheet = sheet;
    notes.list = [];
  }
  const list = await getJson<Note[]>(`/api/sheets/${encodeURIComponent(sheet)}/notes`);
  if (session.sheet === sheet) {
    notes.sheet = sheet;
    notes.list = list;
  }
}

/** Add a note with `text` to the sheet; a blank text is refused. */
export async function addNote(text: string): Promise<void> {
  const sheet = session.sheet;
  const note = await postJson<Note>('/api/notes', { sheet, user: session.user, text });
  if (notes.sheet !== sheet) return;
  notes.list = [note, ...notes.list.filter((n) => n.id !== note.id)];
}
