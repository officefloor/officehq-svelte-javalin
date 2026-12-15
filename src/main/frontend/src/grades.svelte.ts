// The active sheet's grades (A, B and C) and which are retired: a retired grade stays with the
// people already on it but cannot be chosen for a new person or in an edit (the server refuses it).
// Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import type { Grade } from './people.svelte';

export type GradeState = { grade: Grade; retired: boolean };

export const grades = $state<{ sheet: string | null; list: GradeState[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades`;
}

export async function loadGrades(sheet: string): Promise<void> {
  grades.sheet = sheet;
  grades.list = [];
  const list = await getJson<GradeState[]>(base(sheet));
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
