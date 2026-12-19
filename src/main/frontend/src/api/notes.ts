import { getJson, postJson } from './http';

/** A sheet note: the sheet's today when it was added, who added it, and its text. */
export type Note = { id: number; date: string; user: string; text: string };

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/notes`;
}

/** The sheet's notes, newest first. */
export function getNotes(sheet: string): Promise<Note[]> {
  return getJson<Note[]>(base(sheet));
}

/** Add a note; answers the notes as they now are. A blank note is refused. */
export function addNote(sheet: string, text: string): Promise<Note[]> {
  return postJson<Note[]>(base(sheet), { text });
}
