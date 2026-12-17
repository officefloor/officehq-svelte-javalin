// The active sheet's grades and which are retired: a retired grade cannot be chosen for a new person
// or in an edit (the server refuses it), but people on it keep it. Every sheet has A, B and C; more
// can be added to it (a code of one to three capital letters), listed after them.
import { getJson, postJson } from './api/http';
import { BASE_GRADES, GRADES, loadPeople, type Grade } from './people.svelte';

export type GradeRow = { grade: Grade; retired: boolean };

export const grades = $state<{ list: GradeRow[] }>({ list: BASE_GRADES.map((grade) => ({ grade, retired: false })) });

/** Keeps the grade list, and GRADES (every grade select and table), to the sheet's grades. */
function show(list: GradeRow[]): void {
  grades.list = list;
  GRADES.splice(0, GRADES.length, ...list.map((g) => g.grade));
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades`;
}

export async function loadGrades(sheet: string): Promise<void> {
  show(await getJson<GradeRow[]>(base(sheet)));
}

export function clearGrades(): void {
  show(BASE_GRADES.map((grade) => ({ grade, retired: false })));
}

/** Add a grade: a code of one to three capital letters (trimmed) not yet a grade of the sheet. */
export async function addGrade(sheet: string, code: string): Promise<void> {
  const grade = code.trim();
  if (!/^[A-Z]{1,3}$/.test(grade)) throw new Error('Enter a grade as one to three capital letters.');
  if (GRADES.includes(grade)) throw new Error(`Grade ${grade} is already a grade.`);
  show(await postJson<GradeRow[]>(base(sheet), { grade }));
}

/** Retire a grade; a grade already retired is refused. */
export async function retireGrade(sheet: string, grade: string): Promise<void> {
  if (!GRADES.includes(grade)) throw new Error('Choose one of the grades.');
  if (grades.list.some((g) => g.grade === grade && g.retired)) throw new Error(`Grade ${grade} is already retired.`);
  show(await postJson<GradeRow[]>(`${base(sheet)}/retire`, { grade }));
}

/** Merge a grade into another (a steward's): the server gives every person whose grade in force on
 *  the sheet's today is `from` the grade `into` from the sheet's today, as the person form would.
 *  Re-reads the people. Answers how many were moved. */
export async function mergeGrade(sheet: string, from: string, into: string): Promise<number> {
  if (!GRADES.includes(from) || !GRADES.includes(into)) throw new Error('Choose the grades to merge.');
  if (from === into) throw new Error('Choose two different grades to merge.');
  const { merged } = await postJson<{ merged: number }>(`${base(sheet)}/merge`, { from, into });
  await loadPeople(sheet);
  return merged;
}
