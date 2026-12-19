import { getJson, postJson } from './http';
import type { Grade } from './people';

/** A grade on a sheet and whether it is retired: a retired grade cannot be chosen for a new person or
 *  in an edit; the people on it keep it. */
export interface GradeState {
  grade: Grade;
  retired: boolean;
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/grades`;
}

/** Every grade on the sheet, in order, with whether it is retired. */
export function getGrades(sheet: string): Promise<GradeState[]> {
  return getJson<GradeState[]>(base(sheet));
}

/** Add a grade (one to three capital letters, not yet a grade); answers the grades as they now are. */
export function addGrade(sheet: string, grade: Grade): Promise<GradeState[]> {
  return postJson<GradeState[]>(base(sheet), { grade });
}

/** Retire a grade; answers the grades as they now are. A grade already retired is refused. */
export function retireGrade(sheet: string, grade: Grade): Promise<GradeState[]> {
  return postJson<GradeState[]>(`${base(sheet)}/retire`, { grade });
}

/** Merge a grade into another (a steward only): everyone whose grade in force today is the merged
 *  grade is given the other from the sheet's today, and every grade record of theirs on the merged
 *  grade becomes the other (retroactive). Answers how many people were moved. */
export function mergeGrade(sheet: string, from: Grade, into: Grade): Promise<{ merged: number }> {
  return postJson<{ merged: number }>(`${base(sheet)}/merge`, { from, into });
}
