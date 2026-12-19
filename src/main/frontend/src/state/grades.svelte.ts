// The active sheet's grades, shared across the app: A, B and C, then the grades added to the sheet,
// in the order they were added, each with whether it is retired.
//
//   import { sheetGrades, gradeCodes } from './state/grades.svelte';
//   sheetGrades.list   // the grades as last read or changed; set by the grades section
//   gradeCodes()       // every grade's code, in order (A, B and C until the sheet's are read)

import { GRADES, type Grade } from '../api/people';
import type { GradeState } from '../api/grades';

export const sheetGrades = $state<{ list: GradeState[] }>({ list: [] });

/** Every grade on the active sheet, in order: A, B and C until the sheet's grades have been read. */
export function gradeCodes(): Grade[] {
  return sheetGrades.list.length > 0 ? sheetGrades.list.map((g) => g.grade) : GRADES;
}
