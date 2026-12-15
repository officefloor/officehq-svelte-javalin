// The active sheet's grades and which are retired. A retired grade cannot be chosen for a new person or
// in an edit (the server refuses it); people already on it keep it.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadPeople, type Grade } from './people.svelte';
import { loadClaims } from './claims.svelte';

export type GradeRow = { grade: Grade; retired: boolean };

export const grades = $state<{ sheet: string | null; list: GradeRow[] }>({
  sheet: null,
  list: [],
});

/** Re-read the grades of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadGrades(sheet: string): Promise<void> {
  if (grades.sheet !== sheet) {
    grades.sheet = sheet;
    grades.list = [];
  }
  const list = await getJson<GradeRow[]>(`/api/sheets/${encodeURIComponent(sheet)}/grades`);
  if (session.sheet === sheet) {
    grades.sheet = sheet;
    grades.list = list;
  }
}

/** Whether `grade` is retired on the active sheet. */
export function isRetired(grade: string): boolean {
  return grades.list.some((g) => g.grade === grade && g.retired);
}

/** Retire `grade`; an already retired one is refused. */
export async function retireGrade(grade: Grade): Promise<void> {
  const sheet = session.sheet;
  await postJson<GradeRow>('/api/grades/retire', { sheet, user: session.user, grade });
  if (grades.sheet !== sheet) return;
  const row = grades.list.find((g) => g.grade === grade);
  if (row) row.retired = true;
}

/** Merge grade `from` into `into` (a steward only): everyone on `from` today is given `into` from the
 *  sheet's today; a refusal rejects. The sheet's people and claims are re-read, since dues move with
 *  grades. Resolves to how many people were moved. */
export async function mergeGrade(from: Grade, into: Grade): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ merged: number }>('/api/grades/merge', { sheet, user: session.user, from, into });
  if (sheet && session.sheet === sheet) await Promise.all([loadPeople(sheet), loadClaims(sheet)]);
  return r.merged;
}
