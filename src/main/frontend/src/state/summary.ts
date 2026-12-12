// The sheet's summary per grade, worked out from the same state and functions the lists use: the
// summary shows it and a sheet comparison compares it.
import { people, isRetired, GRADES, type Grade } from './people.svelte';
import { isActive } from './claims.svelte';
import { dueTotal } from './rates.svelte';
import { gradeNow } from './grades';

export interface GradeSummary {
  grade: Grade;
  count: number;
  /** Two decimals. */
  due: string;
  active: number;
}

/** Per grade: the people on it today, retired people left out, their due-total and how many are active. */
export function summaryByGrade(): GradeSummary[] {
  return GRADES.map((grade) => {
    const onGrade = people.list.filter((p) => !isRetired(p) && gradeNow(p) === grade);
    return { grade, count: onGrade.length, due: dueTotal(onGrade), active: onGrade.filter((p) => isActive(p.id)).length };
  });
}
