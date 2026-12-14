// The active sheet's plans, in the order added: each a person's amount, start date, every N days or
// a day of the month (monthly), and end date, with how many claims it has made so far. Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import { refreshClaims } from './claims.svelte';

export type Plan = { id: number; personId: number; amount: string; start: string; every: number | null;
  /** The day of the month (1 to 31) of a monthly plan, else null. */
  day: number | null; end: string;
  /** How many claims the plan has made so far. */
  generated: number };

export type PlanInput = { amount: string; start: string; every: string; day: string; end: string };

export const plans = $state<{ sheet: string | null; list: Plan[] }>({ sheet: null, list: [] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export const plansOf = (personId: number): Plan[] => plans.list.filter((p) => p.personId === personId);

export async function loadPlans(sheet: string): Promise<void> {
  plans.sheet = sheet;
  plans.list = [];
  const list = await getJson<Plan[]>(`${base(sheet)}/plans`);
  if (plans.sheet === sheet) plans.list = list;
}

export async function addPlan(sheet: string, personId: number, input: PlanInput): Promise<void> {
  const p = await postJson<Plan>(`${base(sheet)}/people/${personId}/plans`, input);
  if (plans.sheet === sheet && !plans.list.some((x) => x.id === p.id)) plans.list.push(p);
}

/** Makes the plans' due claims; resolves to how many were made, once the screen shows them. */
export async function generatePlans(sheet: string): Promise<number> {
  const r = await postJson<{ made: number; plans: Plan[] }>(`${base(sheet)}/plans/generate`, {});
  if (plans.sheet === sheet) plans.list = r.plans;
  await refreshClaims(sheet);
  return r.made;
}
