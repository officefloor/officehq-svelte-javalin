import { claimsOf } from './claims.svelte';
import type { Person } from './people.svelte';

/** The order of a day's lines on a person's timeline: grade changes, then claims, then holds,
 *  then retirements, then unretirements. */
const KIND_ORDER = { grade: 0, claim: 1, hold: 2, retired: 3, unretired: 4 } as const;

interface TimelineLine {
  date: string;
  kind: keyof typeof KIND_ORDER;
  text: string;
}

/** A person's timeline: one line per dated thing about them, in date order (within a day, by kind
 *  and then by the line's text). A grade from the beginning of time carries no date and
 *  is not listed. */
export function timelineOf(person: Person): string[] {
  const lines: TimelineLine[] = [];
  for (const g of person.grades) {
    if (g.from !== null) lines.push({ date: g.from, kind: 'grade', text: `grade ${g.grade}` });
  }
  for (const c of claimsOf(person.id)) {
    lines.push({ date: c.date, kind: 'claim', text: `claim ${c.amount} ${c.status}` });
  }
  for (const h of person.holds) {
    lines.push({ date: h.from, kind: 'hold', text: h.to === null ? 'hold' : `hold to ${h.to}` });
  }
  for (const r of person.retirements) {
    lines.push({ date: r.from, kind: 'retired', text: 'retired' });
    lines.push({ date: r.to, kind: 'unretired', text: 'unretired' });
  }
  if (person.retiredFrom !== null) {
    lines.push({ date: person.retiredFrom, kind: 'retired', text: 'retired' });
  }
  // By date, then kind, then the line's own text (claims of one day by amount as written, then
  // status); the sort is stable, so identical lines keep the order they were made.
  const order = (x: string, y: string) => (x < y ? -1 : x > y ? 1 : 0);
  lines.sort((a, b) => order(a.date, b.date) || KIND_ORDER[a.kind] - KIND_ORDER[b.kind] || order(a.text, b.text));
  return lines.map((l) => `${l.date} ${l.text}`);
}
