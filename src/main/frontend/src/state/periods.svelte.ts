// The active sheet's periods: a name (unique on the sheet) and a from and to date, both inclusive;
// no two overlap. A claim belongs to the period whose dates contain its date, or to none.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { cents, claims, counts, money } from './claims.svelte';
import { claimDueCents } from './rates.svelte';
import type { Person } from './people.svelte';

export interface Period {
  name: string;
  from: string; // yyyy-mm-dd
  to: string; // yyyy-mm-dd
  closed: boolean;
  closedTotal: string | null; // the due-total fixed when it was closed
  // Each person's due-total fixed when it was closed, by person id (a person missing was added later:
  // 0.00); null while it is open.
  closedDue: Record<string, string> | null;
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

/** Close a period, fixing its due-total; rejects when the store refuses it. */
export async function closePeriod(name: string): Promise<void> {
  const sheet = periods.sheet;
  const closed = await postJson<Period>(`${base(sheet)}/${encodeURIComponent(name)}/close`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((p) => p.name === name);
  if (i >= 0) periods.list[i] = closed;
}

/** Reopen a closed period (a steward only), making its due-total live again; rejects when refused. */
export async function reopenPeriod(name: string): Promise<void> {
  const sheet = periods.sheet;
  const reopened = await postJson<Period>(`${base(sheet)}/${encodeURIComponent(name)}/reopen`, {});
  if (periods.sheet !== sheet) return;
  const i = periods.list.findIndex((p) => p.name === name);
  if (i >= 0) periods.list[i] = reopened;
}

/** The period whose dates contain `date`; null when there is none. */
export function periodOf(date: string): Period | null {
  return periods.list.find((p) => p.from <= date && date <= p.to) ?? null;
}

/** A person's due-total for a period: the one fixed when it was closed (0.00 for a person added after); while open,
 *  the figures of their counted claims whose date falls in it (a claim with no figure adds nothing). */
export function personPeriodDueCents(period: Period, person: Person): bigint {
  if (period.closed && period.closedDue !== null) {
    const fixed = period.closedDue[String(person.id)];
    return fixed === undefined ? 0n : BigInt(cents(fixed));
  }
  let sum = 0n;
  for (const c of claims.list) {
    if (c.personId !== person.id || !counts(c) || c.date < period.from || c.date > period.to) continue;
    sum += claimDueCents(c, person) ?? 0n;
  }
  return sum;
}

export function personPeriodDue(period: Period, person: Person): string {
  return money(Number(personPeriodDueCents(period, person)));
}

/** A period's due-total: the sum of the people's figures for it. */
export function periodDue(period: Period, people: Person[]): string {
  let sum = 0n;
  for (const person of people) sum += personPeriodDueCents(period, person);
  return money(Number(sum));
}
