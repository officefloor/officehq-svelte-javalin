// A person's dated grade: each grade recorded is in force from its from-date (the first one from
// the beginning of time) until the person's next from-date.
import type { Grade, Person } from './people.svelte';
import { sheetToday } from './session.svelte';

/** The person's grade in force on `date`: the one whose from-date is the latest on or before it (no
 *  from-date: from the beginning of time). */
export function gradeOn(person: Person, date: string): Grade {
  let best: { grade: Grade; from: string | null } | null = null;
  for (const g of person.grades) {
    if (g.from !== null && g.from > date) continue;
    if (best === null || (best.from ?? '') < (g.from ?? '')) best = g;
  }
  return best?.grade ?? person.grade;
}

/** The person's grade in force on the sheet's today: the grade the list shows. */
export function gradeNow(person: Person): Grade {
  return gradeOn(person, sheetToday());
}

/** The person's name as the screen shows it: `<name> (<grade in force on the sheet's today>)`. */
export function nameWithGrade(person: Person): string {
  return `${person.name} (${gradeNow(person)})`;
}
