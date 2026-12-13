// The grades of the active sheet and which of them are retired. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadPeople, GRADES, type Grade } from './people.svelte';
import { loadClaims } from './claims.svelte';

/** `list` is the sheet's grades: A, B and C, then those added to it in the order they were added.
 *  `retired` lists the sheet's retired grades: one cannot be chosen for a new person or in an edit. */
export const grades = $state({ sheet: '', list: [...GRADES] as Grade[], retired: [] as Grade[] });

/** A grade's code: one to three capital letters. */
export const GRADE_CODE = /^[A-Z]{1,3}$/;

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
    grades.list = [...GRADES];
    grades.retired = [];
  }
  if (!sheet) return;
  const list = await getJson<{ grade: Grade; retired: boolean }[]>(base(sheet));
  if (session.sheet === sheet) {
    grades.list = list.map((g) => g.grade);
    grades.retired = list.filter((g) => g.retired).map((g) => g.grade);
  }
}

/** Adds `grade` (trimmed) to the sheet; the store refuses anything but one to three capital letters
 *  not yet a grade on it. */
export async function addGrade(grade: Grade): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ grade: Grade }>(base(sheet), { grade: grade.trim() }, session.user);
  if (session.sheet === sheet && !grades.list.includes(r.grade)) grades.list = [...grades.list, r.grade];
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
