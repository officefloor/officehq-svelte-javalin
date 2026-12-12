// The active sheet's rate for each grade (a percent, two decimals), and the dues they give.
// Loaded with the sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { cents, money, countedCents, type Claim } from './claims.svelte';
import type { Grade, Person } from './people.svelte';

export interface Rate {
  grade: Grade;
  pct: string; // two decimals, e.g. "12.50"
}

export const rates = $state({ sheet: '', list: [] as Rate[] });

/** A percent the server accepts: 0 or more, up to two decimals. */
export const PCT = /^(\d{1,7}(\.\d{1,2})?|\.\d{1,2})$/;

/** Shown for a due whose grade has no rate. */
export const NA = 'n/a';

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

export function fetchRates(sheet: string): Promise<Rate[]> {
  return getJson<Rate[]>(base(sheet));
}

export async function setRate(grade: Grade, pct: string): Promise<void> {
  const sheet = rates.sheet;
  const saved = await postJson<Rate>(base(sheet), { grade, pct });
  if (rates.sheet !== sheet) return;
  const i = rates.list.findIndex((r) => r.grade === saved.grade);
  if (i >= 0) rates.list[i] = saved;
  else rates.list.push(saved);
}

export function rateOf(grade: Grade): string | null {
  return rates.list.find((r) => r.grade === grade)?.pct ?? null;
}

/** amount × rate / 100 in whole cents, rounded half up; null when the grade has no rate. Exact
 *  integer arithmetic: cents × hundredths-of-a-percent, divided by 10000. */
function dueCents(amountCents: number, grade: Grade): bigint | null {
  const pct = rateOf(grade);
  if (pct === null) return null;
  const product = BigInt(amountCents) * BigInt(cents(pct));
  return (product + 5000n) / 10000n;
}

function shown(c: bigint | null): string {
  return c === null ? NA : money(Number(c));
}

/** A settled claim's fixed due, or its due at the current rate. */
export function claimDue(claim: Claim, grade: Grade): string {
  if (claim.settledDue !== null) return claim.settledDue;
  return shown(dueCents(cents(claim.amount), grade));
}

/** A person's due-total stays at the current rate over all their counted claims. */
function personDueCents(person: Person): bigint | null {
  return dueCents(countedCents(person.id), person.grade);
}

export function personDue(person: Person): string {
  return shown(personDueCents(person));
}

/** Every person's due-total added up; a person whose grade has no rate is skipped. */
export function dueTotal(people: Person[]): string {
  return shown(people.reduce((sum, p) => sum + (personDueCents(p) ?? 0n), 0n));
}
