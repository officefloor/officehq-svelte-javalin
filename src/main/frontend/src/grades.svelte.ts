// The grades of the active sheet and which of them are retired. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadPeople, type Grade } from './people.svelte';
import { loadClaims } from './claims.svelte';

/** `retired` lists the sheet's retired grades: one cannot be chosen for a new person or in an edit. */
export const grades = $state({ sheet: '', retired: [] as Grade[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades`;
}

/** Whether `grade` is retired on the active sheet. */
export function isGradeRetired(grade: Grade): boolean {
  return grades.retired.includes(grade);
}

/** Re-read the grades of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadGrades(sheet: string): Promise<void> {
  if (grades.sheet !== sheet) {
    grades.sheet = sheet;
    grades.retired = [];
  }
  if (!sheet) return;
  const list = await getJson<{ grade: Grade; retired: boolean }[]>(base(sheet));
  if (session.sheet === sheet) grades.retired = list.filter((g) => g.retired).map((g) => g.grade);
}

/** Retires `grade` on the sheet; the store refuses a grade already retired. */
export async function retireGrade(grade: Grade): Promise<void> {
  const sheet = session.sheet;
  await postJson<{ grade: Grade }>(`${base(sheet)}/retire`, { grade }, session.user);
  if (session.sheet === sheet && !grades.retired.includes(grade)) {
    grades.retired = [...grades.retired, grade].sort();
  }
}

/** A steward merges `from` into `into`: everyone whose grade in force today is `from` is given
 *  `into` from the sheet's today. Answers how many people were changed; the people and claims are
 *  re-read. */
export async function mergeGrade(from: Grade, into: Grade): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ merged: number }>(`${base(sheet)}/merge`, { from, into }, session.user);
  if (session.sheet === sheet) await Promise.all([loadPeople(sheet), loadClaims(sheet)]);
  return r.merged;
}
