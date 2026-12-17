// The active sheet's grades and which are retired: a retired grade cannot be chosen for a new person
// or in an edit (the server refuses it), but people on it keep it.
import { getJson, postJson } from './api/http';
import { GRADES, type Grade } from './people.svelte';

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
