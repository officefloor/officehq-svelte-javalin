// The active sheet's plans (each may name a descendant sheet whose person of the same name gets
// its claims): each a person's amount, start date, every N days or monthly on a day
// of the month (1 to 31), and end date.
// Generating makes the plans' DRAFT claims for the plan dates up to the end and the sheet's today
// that a plan has not made yet; each plan counts how many claims it has made so far, and lists its
// next dates: its first five plan dates after the sheet's today and on or before its end.
import { getJson, postJson } from './api/http';
import { loadPeople } from './people.svelte';

export type Plan = { id: number; personId: number; amount: string; start: string; every: number | null; day: number | null; end: string; generated: number; nextDates: string[]; paused: boolean; changes: PlanChange[]; sheet: string };

/** One change of a plan's amount, made on the sheet's today. */
export type PlanChange = { date: string; amount: string };

export const plans = $state<{ list: Plan[] }>({ list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export async function loadPlans(sheet: string): Promise<void> {
  plans.list = await getJson<Plan[]>(`${base(sheet)}/plans`);
}

export function clearPlans(): void {
  plans.list = [];
}

export function plansOf(personId: number): Plan[] {
  return plans.list.filter((p) => p.personId === personId);
}

export type PlanFields = { amount: string; start: string; every: string; day: string; end: string; sheet: string };

/** Add a plan to the person; the server refuses a bad amount or interval and an end before the start. */
export async function addPlan(sheet: string, personId: number, f: PlanFields): Promise<void> {
  const created = await postJson<Plan>(`${base(sheet)}/people/${personId}/plans`, {
    amount: f.amount.trim(),
    start: f.start.trim(),
    every: f.every.trim(),
    day: f.day.trim(),
    end: f.end.trim(),
    sheet: f.sheet.trim(),
  });
  plans.list.push(created);
}

/** Generate every plan's due claims: answers how many were made. */
export async function generatePlans(sheet: string): Promise<number> {
  const res = await postJson<{ made: number }>(`${base(sheet)}/plans/generate`, {});
  await Promise.all([loadPeople(sheet), loadPlans(sheet)]);
  return res.made;
}

/** Pause (on) or resume a plan from the sheet's today; the server refuses pausing a paused plan or resuming a running one. */
export async function setPlanPaused(sheet: string, planId: number, on: boolean): Promise<void> {
  const updated = await postJson<Plan>(`${base(sheet)}/plans/${planId}/${on ? 'pause' : 'resume'}`, {});
  const i = plans.list.findIndex((p) => p.id === planId);
  if (i >= 0) plans.list[i] = updated;
}

/** Change a plan's amount from the sheet's today (its DRAFT claims take it too); the server refuses a bad amount. */
export async function setPlanAmount(sheet: string, planId: number, amount: string): Promise<void> {
  const updated = await postJson<Plan>(`${base(sheet)}/plans/${planId}/amount`, { amount: amount.trim() });
  const i = plans.list.findIndex((p) => p.id === planId);
  if (i >= 0) plans.list[i] = updated;
  await loadPeople(sheet);
}
