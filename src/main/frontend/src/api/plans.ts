import { getJson, postJson } from './http';

/** A person's plan: an amount (two decimals), a start date, every N days or monthly on a day of the
 *  month (1 to 31; the other is null), and an end date; generated is how many claims it has made so far. */
export interface Plan {
  id: number;
  personId: number;
  amount: string;
  start: string;
  every: number | null;
  day: number | null;
  end: string;
  generated: number;
  /** The descendant sheet the plan's claims are made on (for the person of the same name), or null for its own person. */
  sheet: string | null;
  /** The first five plan dates after the sheet's today and on or before the end, comma and space separated. */
  nextDates: string;
  /** Whether the plan is paused now. */
  paused: boolean;
  /** The plan's amount changes, oldest first: the sheet's today each was made on and the new amount. */
  changes: PlanChange[];
}

export interface PlanChange {
  date: string;
  amount: string;
}

export interface PlanInput {
  amount: string;
  start: string;
  every: string;
  day: string;
  end: string;
  /** One of the sheet's descendants to make the claims on; blank for the plan's own person. */
  sheet: string;
}

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}`;
}

/** The sheet's plans, in the order they were added. */
export function listPlans(sheet: string): Promise<Plan[]> {
  return getJson<Plan[]>(`${base(sheet)}/plans`);
}

/** Add a plan to a person; answers the sheet's plans. A bad amount, date or interval, an end
 *  before the start, or a sheet that is not a descendant, is refused (400). */
export function addPlan(sheet: string, personId: number, input: PlanInput): Promise<Plan[]> {
  return postJson<Plan[]>(`${base(sheet)}/people/${personId}/plans`, input);
}

/** Make the DRAFT claims every plan is due by the sheet's today: how many were made. */
export function generatePlans(sheet: string): Promise<{ made: number }> {
  return postJson<{ made: number }>(`${base(sheet)}/plans/generate`, {});
}

/** Pause a plan as of the sheet's today; answers the sheet's plans. Refused (409) when already paused. */
export function pausePlan(sheet: string, planId: number): Promise<Plan[]> {
  return postJson<Plan[]>(`${base(sheet)}/plans/${planId}/pause`, {});
}

/** Resume a paused plan as of the sheet's today; answers the sheet's plans. Refused (409) when not paused. */
export function resumePlan(sheet: string, planId: number): Promise<Plan[]> {
  return postJson<Plan[]>(`${base(sheet)}/plans/${planId}/resume`, {});
}

/** Change a plan's amount as of the sheet's today; answers the sheet's plans. A bad amount is refused (400). */
export function changePlanAmount(sheet: string, planId: number, amount: string): Promise<Plan[]> {
  return postJson<Plan[]>(`${base(sheet)}/plans/${planId}/amount`, { amount });
}
