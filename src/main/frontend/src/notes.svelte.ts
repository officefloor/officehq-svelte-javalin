// The active sheet's notes, newest first: each with the sheet's today when it was added and who added it.
import { getJson, postJson } from './api/http';

export type Note = { id: number; day: string; by: string; text: string };

export const notes = $state<{ list: Note[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/notes`;
}

export async function loadNotes(sheet: string): Promise<void> {
  notes.list = await getJson<Note[]>(base(sheet));
}

export function clearNotes(): void {
  notes.list = [];
}

/** Add a note; a blank text is refused. */
export async function addNote(sheet: string, text: string): Promise<void> {
  const value = text.trim();
  if (value === '') throw new Error("Enter the note's text.");
  notes.list = await postJson<Note[]>(base(sheet), { text: value });
}
