// The active sheet's grades and which are retired. A retired grade cannot be chosen for a new person or
// in an edit (the server refuses it); people already on it keep it.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadPeople, GRADES, BUILT_IN_GRADES, type Grade } from './people.svelte';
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
    showGrades([...BUILT_IN_GRADES]);
  }
  const list = await getJson<GradeRow[]>(`/api/sheets/${encodeURIComponent(sheet)}/grades`);
  if (session.sheet === sheet) {
    grades.sheet = sheet;
    grades.list = list;
    showGrades(list.map((g) => g.grade));
  }
}

/** Every grade select, the summary and the rates list the grades in `codes`. */
function showGrades(codes: Grade[]): void {
  GRADES.splice(0, GRADES.length, ...codes);
}

/** Add `grade` (trimmed) to the active sheet: one to three capital letters not yet a grade; anything
 *  else is refused (the server checks it too). */
export async function addGrade(grade: string): Promise<void> {
  const sheet = session.sheet;
  const code = grade.trim();
  const row = await postJson<GradeRow>('/api/grades', { sheet, user: session.user, grade: code });
  if (grades.sheet !== sheet) return;
  if (!grades.list.some((g) => g.grade === row.grade)) {
    grades.list.push(row);
    showGrades(grades.list.map((g) => g.grade));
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
