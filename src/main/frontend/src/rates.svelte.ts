// The active sheet's rate for each grade (a percent with two decimals), and the dues they give.
import { getJson, postJson } from './api/http';
import { GRADES, cents, claimedCents, type Claim, type Grade, type Person } from './people.svelte';

export type Rate = { grade: Grade; pct: string };

export const rates = $state<{ byGrade: Partial<Record<Grade, string>> }>({ byGrade: {} });

const PCT = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/rates`;
}

/** Re-read the sheet's rates from the store. */
export async function loadRates(sheet: string): Promise<void> {
  const list = await getJson<Rate[]>(base(sheet));
  rates.byGrade = Object.fromEntries(list.map((r) => [r.grade, r.pct]));
}

export async function setRate(sheet: string, grade: string, pct: string): Promise<void> {
  const p = pct.trim();
  if (!GRADES.includes(grade as Grade)) throw new Error('Choose a grade: A, B or C.');
  if (!p) throw new Error('Enter a rate.');
  if (!PCT.test(p)) throw new Error('Enter a rate of 0.00 or more, with up to two decimals.');
  const saved = await postJson<Rate>(base(sheet), { grade, pct: p });
  rates.byGrade[saved.grade] = saved.pct;
}

/** An amount (in cents) times a rate, divided by 100, rounded half up, in cents; null with no rate. */
function dueCents(amountCents: number, grade: Grade): number | null {
  const pct = rates.byGrade[grade];
  if (pct === undefined) return null;
  // cents × hundredths of a percent = 1/10000 of a cent; amounts are never negative.
  const exact = BigInt(amountCents) * BigInt(cents(pct));
  return Number((exact + 5000n) / 10000n);
}

/** A claim's due, in cents: the figure fixed when it was settled, else live at its person's grade's rate; null with neither. */
export function claimDue(c: Claim, grade: Grade): number | null {
  return c.due !== null ? cents(c.due) : dueCents(cents(c.amount), grade);
}

/** A person's due-total: their claimed times their grade's rate, in cents; null with no rate. */
export function personDue(p: Person): number | null {
  return dueCents(claimedCents(p), p.grade);
}
