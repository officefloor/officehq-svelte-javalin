// The active sheet's plans, in the order added: each a person's amount, start date, every N days or
// a day of the month (monthly), and end date, with how many claims it has made so far. Re-read whenever a sheet is loaded.
import { getJson, postJson } from './api/http';
import { refreshClaims } from './claims.svelte';
import { session } from './session.svelte';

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

const iso = (d: Date): string => d.toISOString().slice(0, 10);
const utc = (s: string): Date => new Date(`${s}T00:00:00Z`);

/** The plan's next dates: its first `count` plan dates after the sheet's today and on or before its
 *  end, in order (the start, then every N days; or monthly on its day, clamped to the month's last
 *  day, those before the start left out). Empty while the sheet's today is unknown. */
export function nextDates(p: Plan, count = 5): string[] {
  const today = session.today;
  if (today === null) return [];
  const out: string[] = [];
  if (p.day !== null) {
    const start = utc(p.start);
    for (let y = start.getUTCFullYear(), m = start.getUTCMonth(); out.length < count; m++) {
      const last = new Date(Date.UTC(y, m + 1, 0)).getUTCDate();
      const d = iso(new Date(Date.UTC(y, m, Math.min(p.day, last))));
      if (d > p.end) break;
      if (d >= p.start && d > today) out.push(d);
    }
  } else if (p.every !== null && p.every >= 1) {
    const step = p.every * 86_400_000;
    let t = utc(p.start).getTime();
    const after = utc(today).getTime();
    if (t <= after) t += (Math.floor((after - t) / step) + 1) * step;
    for (; out.length < count; t += step) {
      const d = iso(new Date(t));
      if (d > p.end) break;
      out.push(d);
    }
  }
  return out;
}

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
