// The active sheet's grades: A, B and C, then the grades added to the sheet, in the order added.
// Every grade select, the summary, the rates and the rate calendar list these. Loaded with the
// sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';

export type Grade = string;

/** The grades every sheet has. */
export const BUILT_IN_GRADES: readonly Grade[] = ['A', 'B', 'C'];

/** The active sheet's grades; changed in place, so every list of grades follows it. */
export const GRADES: Grade[] = $state([...BUILT_IN_GRADES]);

/** Which sheet `GRADES` belongs to. */
export const sheetGrades = $state({ sheet: '' });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades`;
}

export function fetchGrades(sheet: string): Promise<Grade[]> {
  return getJson<Grade[]>(base(sheet));
}

/** Shows `list` as the sheet's grades (built-in ones only while the sheet loads). */
export function showGrades(sheet: string, list: readonly Grade[]): void {
  sheetGrades.sheet = sheet;
  GRADES.splice(0, GRADES.length, ...list);
}

/** Adds a grade to the active sheet; rejects when refused (not one to three capital letters, or
 *  the sheet already has it). */
export async function addGrade(code: string): Promise<Grade> {
  const sheet = sheetGrades.sheet;
  const added = await postJson<{ code: Grade }>(base(sheet), { code });
  if (sheetGrades.sheet === sheet && !GRADES.includes(added.code)) GRADES.push(added.code);
  return added.code;
}
