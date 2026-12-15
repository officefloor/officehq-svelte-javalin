// The active sheet's grades (A, B and C, then those added to it in the order added) and which are retired: a retired grade stays with the
// people already on it but cannot be chosen for a new person or in an edit (the server refuses it).
// Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import { replacePeople, type Grade, type Person } from './people.svelte';

export type GradeState = { grade: Grade; retired: boolean };

/** `merged`: how many people the last grade merge on this sheet moved (null: none yet, or one running). */
export const grades = $state<{ sheet: string | null; list: GradeState[]; merged: number | null }>({ sheet: null, list: [], merged: null });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades`;
}

export async function loadGrades(sheet: string): Promise<void> {
  grades.sheet = sheet;
  grades.list = [];
  grades.merged = null;
  const list = await getJson<GradeState[]>(base(sheet));
  if (grades.sheet === sheet) grades.list = list;
}

/** The grades every sheet has. */
export const STANDING_GRADES: Grade[] = ['A', 'B', 'C'];

/** A grade code a grade can be added with: one to three capital letters. */
export function validGradeCode(code: string): boolean {
  return /^[A-Z]{1,3}$/.test(code);
}

/** The active sheet's grades, in order (A, B and C while they are being read). */
export function sheetGrades(): Grade[] {
  return grades.list.length === 0 ? STANDING_GRADES : grades.list.map((g) => g.grade);
}

/** Adds a grade to the sheet; a code that is not one to three capital letters, or already a grade, is refused. */
export async function addGrade(sheet: string, grade: Grade): Promise<void> {
  const list = await postJson<GradeState[]>(base(sheet), { grade });
  if (grades.sheet === sheet) grades.list = list;
}

/** Whether the grade is retired on the active sheet (as last read). */
export function isGradeRetired(grade: string): boolean {
  return grades.list.some((g) => g.grade === grade && g.retired);
}

/** Retires a grade on the sheet; an unknown grade, or one already retired, is refused. */
export async function retireGrade(sheet: string, grade: Grade): Promise<void> {
  const list = await postJson<GradeState[]>(`${base(sheet)}/retire`, { grade });
  if (grades.sheet === sheet) grades.list = list;
}

/** Merges a grade into another (a steward only): everyone on `from` today is given `into` from the
 *  sheet's today, as the person form would. Resolves to how many people were moved. */
export async function mergeGrade(sheet: string, from: Grade, into: Grade): Promise<number> {
  const r = await postJson<{ merged: number; people: Person[] }>(`${base(sheet)}/merge`, { from, into });
  replacePeople(sheet, r.people);
  if (grades.sheet === sheet) grades.merged = r.merged;
  return r.merged;
}
