// The active sheet's plans: each makes DRAFT claims for its person (an amount, from a start date,
// every N days or monthly on a day of the month, to an end date) when the screen's generate button is pressed. Loaded with the
// sheet's people (people.svelte.ts).
import { getJson, postJson } from '../api/http';
import { claims, type Claim } from './claims.svelte';

export interface Plan {
  id: number;
  personId: number;
  amount: string; // two decimals
  start: string;
  every: number | null; // null for a monthly plan
  day: number | null; // day of the month (1 to 31) for a monthly plan, else null
  end: string;
  generated: number; // claims made so far
  next: string[]; // first five plan dates after the sheet's today, on or before the end, not paused
  paused: boolean; // paused and not yet resumed
  pauses: { from: string; to: string | null }[]; // dates from `from` up to (not on) `to` are skipped
  changes: { date: string; amount: string }[]; // amount changes, oldest first: on `date` it became `amount`
  sheet: string | null; // a descendant sheet whose namesake person gets the claims, else null
}

export interface PlanInput {
  amount: string;
  start: string;
  every: string;
  day: string;
  end: string;
  sheet: string; // blank, or one of the sheet's descendants
}

export const plans = $state({ sheet: '', list: [] as Plan[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

export function fetchPlans(sheet: string): Promise<Plan[]> {
  return getJson<Plan[]>(`${base(sheet)}/plans`);
}

export function plansOf(personId: number): Plan[] {
  return plans.list.filter((p) => p.personId === personId);
}

/** Add a plan for the person; rejects when refused. */
export async function addPlan(personId: number, input: PlanInput): Promise<void> {
  const sheet = plans.sheet;
  const added = await postJson<Plan>(`${base(sheet)}/people/${personId}/plans`, input);
  if (plans.sheet !== sheet) return;
  plans.list.push(added);
}

/** Generate the plans' due claims: how many were made; rejects when refused. */
export async function generatePlans(): Promise<number> {
  const sheet = plans.sheet;
  const res = await postJson<{ made: number; claims: Claim[]; plans: Plan[] }>(`${base(sheet)}/plans/generate`, {});
  if (plans.sheet !== sheet) return res.made;
  plans.list = res.plans;
  if (claims.sheet === sheet) {
    for (const c of res.claims) claims.list.unshift(c);
  }
  return res.made;
}

/** Pause (true) or resume (false) a plan; rejects when refused. */
export async function setPlanPaused(planId: number, on: boolean): Promise<void> {
  const sheet = plans.sheet;
  const updated = await postJson<Plan>(`${base(sheet)}/plans/${planId}/${on ? 'pause' : 'resume'}`, {});
  if (plans.sheet !== sheet) return;
  const i = plans.list.findIndex((p) => p.id === planId);
  if (i >= 0) plans.list[i] = updated;
}

/** Change a plan's amount from the sheet's today on (its drafts take it too); rejects when refused. */
export async function setPlanAmount(planId: number, amount: string): Promise<void> {
  const sheet = plans.sheet;
  const res = await postJson<{ plan: Plan; claims: Claim[] }>(`${base(sheet)}/plans/${planId}/amount`, { amount });
  if (plans.sheet !== sheet) return;
  const i = plans.list.findIndex((p) => p.id === planId);
  if (i >= 0) plans.list[i] = res.plan;
  if (claims.sheet === sheet) {
    // the plan's drafts took the new amount
    for (const c of res.claims) {
      const j = claims.list.findIndex((x) => x.id === c.id);
      if (j >= 0) claims.list[j] = c;
    }
  }
}
