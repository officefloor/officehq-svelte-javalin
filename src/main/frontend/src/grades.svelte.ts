// The loaded sheet's grades, in order: the built-in A, B and C, then each grade added on the sheet.
// Every grade select, the summary, the rates and the rate calendar list these.
//
//   import { grades, setGrades } from './grades.svelte';

export type Grade = string;

/** The grades every sheet starts with. */
export const BUILT_IN_GRADES: readonly Grade[] = ['A', 'B', 'C'];

/** The loaded sheet's grades; mutated in place, never reassigned. */
export const grades: Grade[] = $state([...BUILT_IN_GRADES]);

/** Show these grades (the sheet's list as the server gives it). */
export function setGrades(list: Grade[]): void {
  grades.splice(0, grades.length, ...list);
}

/** Add a grade to the end of the list, if not already there. */
export function addGrade(grade: Grade): void {
  if (!grades.includes(grade)) grades.push(grade);
}
