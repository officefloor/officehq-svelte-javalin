// The active sheet's grades and which are retired: a retired grade cannot be chosen for a new person
// or in an edit (the server refuses it), but people on it keep it.
import { getJson, postJson } from './api/http';
import { GRADES, loadPeople, type Grade } from './people.svelte';

export type GradeRow = { grade: Grade; retired: boolean };

export const grades = $state<{ list: GradeRow[] }>({ list: GRADES.map((grade) => ({ grade, retired: false })) });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades`;
}

export async function loadGrades(sheet: string): Promise<void> {
  grades.list = await getJson<GradeRow[]>(base(sheet));
}

export function clearGrades(): void {
  grades.list = GRADES.map((grade) => ({ grade, retired: false }));
}

/** Retire a grade; a grade already retired is refused. */
export async function retireGrade(sheet: string, grade: string): Promise<void> {
  if (!GRADES.includes(grade as Grade)) throw new Error('Choose a grade: A, B or C.');
  if (grades.list.some((g) => g.grade === grade && g.retired)) throw new Error(`Grade ${grade} is already retired.`);
  grades.list = await postJson<GradeRow[]>(`${base(sheet)}/retire`, { grade });
}

/** Merge a grade into another (a steward's): the server gives every person whose grade in force on
 *  the sheet's today is `from` the grade `into` from the sheet's today, as the person form would.
 *  Re-reads the people. Answers how many were moved. */
export async function mergeGrade(sheet: string, from: string, into: string): Promise<number> {
  if (!GRADES.includes(from as Grade) || !GRADES.includes(into as Grade)) throw new Error('Choose the grades to merge: A, B or C.');
  if (from === into) throw new Error('Choose two different grades to merge.');
  const { merged } = await postJson<{ merged: number }>(`${base(sheet)}/merge`, { from, into });
  await loadPeople(sheet);
  return merged;
}
