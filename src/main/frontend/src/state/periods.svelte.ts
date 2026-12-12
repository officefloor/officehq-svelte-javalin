// The active sheet's periods: a name (unique on the sheet) and a from and to date, both inclusive;
// no two overlap. A claim belongs to the period whose dates contain its date, or to none.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { claims, counts, money } from './claims.svelte';
import { claimDueCents } from './rates.svelte';
import type { Person } from './people.svelte';

export interface Period {
  name: string;
  from: string; // yyyy-mm-dd
  to: string; // yyyy-mm-dd
}

export const periods = $state({ sheet: '', list: [] as Period[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

export function fetchPeriods(sheet: string): Promise<Period[]> {
  return getJson<Period[]>(base(sheet));
}

export async function addPeriod(name: string, from: string, to: string): Promise<void> {
  const sheet = periods.sheet;
  const added = await postJson<Period>(base(sheet), { name, from, to });
  if (periods.sheet === sheet) periods.list.push(added);
}

/** The period whose dates contain `date`; null when there is none. */
export function periodOf(date: string): Period | null {
  return periods.list.find((p) => p.from <= date && date <= p.to) ?? null;
}

/** A period's due-total: the figures of the counted claims whose date falls in it (a claim with no
 *  figure adds nothing). */
export function periodDue(period: Period, people: Person[]): string {
  let sum = 0n;
  for (const c of claims.list) {
    if (!counts(c) || c.date < period.from || c.date > period.to) continue;
    const person = people.find((p) => p.id === c.personId);
    if (person) sum += claimDueCents(c, person.grade) ?? 0n;
  }
  return money(Number(sum));
}
