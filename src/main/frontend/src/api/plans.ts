import { getJson, postJson } from './http';
import type { Claim } from './claims';

/** A person's plan: an amount every N days, or monthly on a day of the month, from a start date to an end date. */
export interface Plan {
  id: number;
  personId: number;
  amount: string;
  start: string;
  /** Every N days; null for a monthly plan. */
  every: number | null;
  /** The day of the month (1 to 31) a monthly plan runs on; null for an every-N-days plan. */
  day: number | null;
  end: string;
  /** How many claims the plan has made so far. */
  generated: number;
  /** The first five plan dates after the sheet's today and on or before the end, in date order. */
  nextDates: string[];
  /** Whether the plan is paused now: its dates from the pause on are skipped until it is resumed. */
  paused: boolean;
  /** The plan's amount changes, oldest first, each as `<date> amount=<amount>`. */
  changes: string[];
  /** The descendant sheet the plan's claims are generated on; null for the plan's own sheet. */
  sheet: string | null;
}

/** What a plan form submits; blank fields are sent as typed, for the server to refuse. */
export interface PlanInput {
  amount: string;
  start: string;
  every: string;
  day: string;
  end: string;
  /** A descendant sheet's id to generate the claims on, or blank for this sheet. */
  sheet: string;
}

/** A generate done: how many claims it made, the claims made, and every plan now. */
export interface Generated {
  made: number;
  claims: Claim[];
  plans: Plan[];
}

function base(sheetId: string): string {
  return `/api/sheets/${encodeURIComponent(sheetId)}`;
}

/** Every plan on the sheet, in the order added. */
export function listPlans(sheetId: string): Promise<Plan[]> {
  return getJson<Plan[]>(`${base(sheetId)}/plans`);
}

/** Add a plan for a person; answers the plan added. */
export function addPlan(sheetId: string, personId: number, input: PlanInput): Promise<Plan> {
  return postJson<Plan>(`${base(sheetId)}/people/${personId}/plans`, input);
}

/** Pause a running plan, or resume a paused one, from the sheet's today; answers every plan now. */
export function setPlanPaused(sheetId: string, planId: number, paused: boolean): Promise<Plan[]> {
  return postJson<Plan[]>(`${base(sheetId)}/plans/${planId}/${paused ? 'pause' : 'resume'}`, {});
}

/** Change a plan's amount for the claims generated from the sheet's today on; answers every plan now. */
export function setPlanAmount(sheetId: string, planId: number, amount: string): Promise<Plan[]> {
  return postJson<Plan[]>(`${base(sheetId)}/plans/${planId}/amount`, { amount });
}

/** Make every plan's claims that are due and not made yet. */
export function generatePlans(sheetId: string): Promise<Generated> {
  return postJson<Generated>(`${base(sheetId)}/plans/generate`, {});
}
