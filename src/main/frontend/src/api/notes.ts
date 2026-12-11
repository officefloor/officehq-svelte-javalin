import { getJson, postJson } from './http';

/** A note on the sheet: the sheet's today when it was added, who added it, and its text. */
export interface Note {
  id: number;
  addedOn: string;
  addedBy: string;
  text: string;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/notes`;
}

/** The sheet's notes, newest first (under an as-of date, those added by then). */
export function listNotes(sheetId: string): Promise<Note[]> {
  return getJson<Note[]>(base(sheetId));
}

/** Add a note; refused when blank. Answers the note added. */
export function addNote(sheetId: string, text: string): Promise<Note> {
  return postJson<Note>(base(sheetId), { text });
}
