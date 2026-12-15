// The active sheet's periods: a name (unique on the sheet) and a from and to date (YYYY-MM-DD),
// inclusive, no two overlapping. A claim belongs to the period whose dates contain its date, or to none.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { claims, counts } from './claims.svelte';
import { people } from './people.svelte';
import { claimDueCents } from './rates.svelte';

export type Period = { id: number; name: string; from: string; to: string };

/** `list` is ordered by from-date. */
export const periods = $state<{ sheet: string | null; list: Period[] }>({ sheet: null, list: [] });

/** The period whose dates contain `date`; undefined when none does. */
export function periodOf(date: string): Period | undefined {
  return periods.list.find((p) => p.from <= date && date <= p.to);
}

/** A period's due-total in cents: the figures of the counted claims whose date falls in it. */
export function periodDueCents(p: Period): number {
  let sum = 0;
  for (const c of claims.list) {
    if (!counts(c) || c.date < p.from || c.date > p.to) continue;
    const person = people.list.find((x) => x.id === c.personId);
    if (person) sum += claimDueCents(c, person.grade) ?? 0;
  }
  return sum;
}

/** Re-read the periods of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadPeriods(sheet: string): Promise<void> {
  if (periods.sheet !== sheet) {
    periods.sheet = sheet;
    periods.list = [];
  }
  const list = await getJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods`);
  if (session.sheet === sheet) {
    periods.sheet = sheet;
    periods.list = list;
  }
}

/** Add a period; refused (rejects) for a name already used or dates overlapping another period. */
export async function addPeriod(name: string, from: string, to: string): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Period>('/api/periods', { sheet, user: session.user, name, from, to });
  if (periods.sheet !== sheet) return;
  periods.list = [...periods.list, p].sort((a, b) => a.from.localeCompare(b.from));
}
