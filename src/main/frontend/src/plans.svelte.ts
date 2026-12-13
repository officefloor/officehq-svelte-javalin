// The plans of the active sheet, in the order they were added. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { loadClaims } from './claims.svelte';

/** A plan: a DRAFT claim of `amount` on every plan date (from `start`, every `every` days, or
 *  monthly on day `day` of the month, falling on a shorter month's last day) up to
 *  `end` and the sheet's today, made by generating; `generated` is how many it has made so far. */
export type Plan = { id: number; personId: number; amount: string; start: string; every: number | null; day: number | null; end: string; generated: number;
  /** The descendant sheet the plan's claims are made on (for the person of the same name there); null: this sheet. */
  sheet: string | null;
  /** Whether the plan is paused (and not yet resumed). */
  paused: boolean;
  /** The first five plan dates after the sheet's today and on or before the end, in order. */
  nextDates: string[];
  /** The plan's amount changes, oldest first: the sheet's today when made and the new amount. */
  changes: { date: string; amount: string }[] };

export const plans = $state({ sheet: '', list: [] as Plan[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** Re-read the plans of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadPlans(sheet: string): Promise<void> {
  if (plans.sheet !== sheet) {
    plans.sheet = sheet;
    plans.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Plan[]>(`${base(sheet)}/plans`);
  if (session.sheet === sheet) plans.list = list;
}

/** The plans of a person, in the order they were added. */
export function plansOf(personId: number): Plan[] {
  return plans.list.filter((p) => p.personId === personId);
}

/** Adds a plan to a person; the store refuses a bad amount, interval or day of the month, an end before the start, or a sheet that is not a descendant. */
export async function addPlan(personId: number, f: { amount: string; start: string; every: string; day: string; end: string; sheet: string }): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Plan>(`${base(sheet)}/people/${personId}/plans`, f, session.user);
  if (session.sheet === sheet && !plans.list.some((x) => x.id === p.id)) plans.list.push(p);
}

/** Makes every plan's due claims; answers how many were made. The claims and plans are re-read. */
export async function generatePlans(): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ made: number }>(`${base(sheet)}/plans/generate`, {}, session.user);
  if (session.sheet === sheet) await Promise.all([loadClaims(sheet), loadPlans(sheet)]);
  return r.made;
}

/** Pauses (`on`) or resumes a plan from the sheet's today; the store refuses pausing a paused plan or resuming a running one. */
export async function setPlanPaused(planId: number, on: boolean): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Plan>(`${base(sheet)}/plans/${planId}/${on ? 'pause' : 'resume'}`, {}, session.user);
  if (session.sheet !== sheet) return;
  const i = plans.list.findIndex((x) => x.id === p.id);
  if (i >= 0) plans.list[i] = p;
}

/** Changes a plan's amount from the sheet's today; the store refuses a bad amount. The claims it
 *  generated that are still DRAFT take the new amount too, so the claims are re-read. */
export async function changePlanAmount(planId: number, amount: string): Promise<void> {
  const sheet = session.sheet;
  const p = await postJson<Plan>(`${base(sheet)}/plans/${planId}/amount`, { amount }, session.user);
  if (session.sheet !== sheet) return;
  const i = plans.list.findIndex((x) => x.id === p.id);
  if (i >= 0) plans.list[i] = p;
  await loadClaims(sheet);
}
