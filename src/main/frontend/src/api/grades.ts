import { getJson, postJson } from './http';
import type { Grade } from './people';

/** A grade of the sheet and whether it is retired. */
export interface GradeState {
  grade: Grade;
  retired: boolean;
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}/grades`;
}

/** Every grade, in order, and whether it is retired on the sheet. */
export function listGrades(sheetId: string): Promise<GradeState[]> {
  return getJson<GradeState[]>(base(sheetId));
}

/** Retire a grade; refused when it is already retired. Answers every grade as it now is. */
export function retireGrade(sheetId: string, grade: Grade): Promise<GradeState[]> {
  return postJson<GradeState[]>(`${base(sheetId)}/retire`, { grade });
}
