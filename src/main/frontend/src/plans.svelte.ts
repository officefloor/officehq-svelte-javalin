// The active sheet's plans, in the order they were added. A plan belongs to a person: an amount, a start
// date, either every N days (a whole number, at least 1) or monthly on a day of the month (1 to 31, a day
// beyond a month's length falling on its last day) and an end date (never before the start). Generating
// makes the DRAFT claims of every plan date due by the sheet's today that has none yet; `generated` is how
// many claims a plan has made so far.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadClaims } from './claims.svelte';

export type Plan = { id: number; personId: number; amount: string; start: string; every: number | null; day: number | null; end: string; generated: number;
  paused: boolean; pauses: Pause[]; changes: Change[] };

/** A change of a plan's amount: the day it was made and the new amount. */
export type Change = { date: string; amount: string };

/** A pause of a plan: from the day it was paused to the day it was resumed (null while still paused). */
export type Pause = { from: string; to: string | null };

export const plans = $state<{ sheet: string | null; list: Plan[] }>({ sheet: null, list: [] });

/** The plans of one person, in the order they were added. */
export function plansOf(personId: number): Plan[] {
  return plans.list.filter((p) => p.personId === personId);
}

/** Re-read the plans of `sheet` from the store; a reply for a sheet no longer active is dropped. */
export async function loadPlans(sheet: string): Promise<void> {
  if (plans.sheet !== sheet) {
    plans.sheet = sheet;
    plans.list = [];
  }
  const list = await getJson<Plan[]>(`/api/sheets/${encodeURIComponent(sheet)}/plans`);
  if (session.sheet === sheet) {
    plans.sheet = sheet;
    plans.list = list;
  }
}

/** Add a plan for a person; a bad amount or interval, or an end before the start, is refused (rejects). */
export async function addPlan(personId: number, f: { amount: string; start: string; every: string; day: string; end: string; target: string }): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Plan>(`/api/people/${personId}/plans`, { sheet, user: session.user, ...f });
  if (plans.sheet !== sheet || plans.list.some((x) => x.id === p.id)) return;
  plans.list.push(p);
}

/** Generate the claims of every plan on the sheet; resolves to how many were made, once the claims and
 *  plans shown are re-read. */
export async function generatePlans(): Promise<number> {
  const sheet = session.sheet!;
  const res = await postJson<{ made: number }>('/api/plans/generate', { sheet, user: session.user });
  await Promise.all([loadClaims(sheet), loadPlans(sheet)]);
  return res.made;
}

/** Pause (`on`) or resume a plan from the sheet's today; pausing a paused plan or resuming a running one is
 *  refused (rejects). Resolves once the plans shown are re-read. */
export async function pausePlan(planId: number, on: boolean): Promise<void> {
  const sheet = session.sheet!;
  await postJson(`/api/plans/${planId}/${on ? 'pause' : 'resume'}`, { sheet, user: session.user });
  await loadPlans(sheet);
}

/** Change a plan's amount from the sheet's today: the claims generated from then on take it, and so do the
 *  claims it already generated that are still DRAFT. A bad amount is refused (rejects). Resolves once the plans
 *  and claims shown are re-read. */
export async function changePlanAmount(planId: number, amount: string): Promise<void> {
  const sheet = session.sheet!;
  await postJson(`/api/plans/${planId}/amount`, { sheet, user: session.user, amount });
  await Promise.all([loadClaims(sheet), loadPlans(sheet)]);
}

/** Whether a plan date falls in one of the plan's pauses: on or after the day paused, before the day resumed. */
function skipped(p: Plan, s: string): boolean {
  return p.pauses.some((x) => s >= x.from && (x.to === null || s < x.to));
}

/** A date (YYYY-MM-DD) of the given year, month (1-12) and day, as text. */
function ymd(y: number, m: number, d: number): string {
  return `${String(y).padStart(4, '0')}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`;
}

/** The first `count` plan dates after `today` and on or before the plan's end, those in a pause left out
 *  (none at all while the plan is paused): the start, then every N days,
 *  or monthly on its day (a day beyond a month's length falling on its last day, dates before the start left out). */
export function nextDates(p: Plan, today: string | null, count = 5): string[] {
  const out: string[] = [];
  if (today === null || p.paused) return out;
  const [sy, sm, sd] = p.start.split('-').map(Number);
  if (p.every !== null) {
    const step = p.every * 86_400_000;
    for (let t = Date.UTC(sy, sm - 1, sd); out.length < count; t += step) {
      const d = new Date(t);
      const s = ymd(d.getUTCFullYear(), d.getUTCMonth() + 1, d.getUTCDate());
      if (s > p.end) break;
      if (s > today && !skipped(p, s)) out.push(s);
    }
    return out;
  }
  const day = p.day ?? 1;
  for (let y = sy, m = sm; out.length < count; m === 12 ? ((y += 1), (m = 1)) : (m += 1)) {
    if (ymd(y, m, 1) > p.end) break;
    const last = new Date(Date.UTC(y, m, 0)).getUTCDate();
    const s = ymd(y, m, Math.min(day, last));
    if (s >= p.start && s <= p.end && s > today && !skipped(p, s)) out.push(s);
  }
  return out;
}
