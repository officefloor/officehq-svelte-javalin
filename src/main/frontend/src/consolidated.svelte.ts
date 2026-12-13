// The figures of the active sheet's descendants (its children, the sheets naming it as their
// parent, their children, and so on), each as that sheet shows them, added up; as of the screen's
// as-of date when it has one (each sheet as it stood at the end of that day). Shared reactive state.
import { getJson } from './api/http';
import { session } from './session.svelte';

export const descendants = $state({ sheet: '', people: 0, dueCents: 0n, overdueCents: 0n,
  // Per grade, the descendants' due-totals of the people on it (retired left out), added up; per
  // status, how many of their claims have it.
  gradeDueCents: {} as Record<string, bigint>, statusCounts: {} as Record<string, number>,
  // The sheet's own figures as the store works them out (null until read), as of the same date.
  self: null as { people: number; dueCents: bigint; overdueCents: bigint } | null });

function cents(amount: string): bigint {
  const negative = amount.startsWith('-');
  const [whole, frac = ''] = amount.replace('-', '').split('.');
  const n = BigInt(whole || '0') * 100n + BigInt((frac + '00').slice(0, 2));
  return negative ? -n : n;
}

/** Re-read the descendants' figures of `sheet`. A reply for a sheet no longer active is dropped. */
export async function loadDescendants(sheet: string): Promise<void> {
  if (descendants.sheet !== sheet) {
    descendants.sheet = sheet;
    descendants.people = 0;
    descendants.dueCents = 0n;
    descendants.overdueCents = 0n;
    descendants.gradeDueCents = {};
    descendants.statusCounts = {};
    descendants.self = null;
  }
  if (!sheet) return;
  type Figures = { people: number; dueTotal: string; overdueTotal: string };
  const res = await getJson<Figures & { gradeDue: Record<string, string>; statusCount: Record<string, number>; self: Figures | null }>(
    `/api/sheets/${encodeURIComponent(sheet)}/descendants`);
  if (session.sheet === sheet) {
    descendants.people = res.people;
    descendants.dueCents = cents(res.dueTotal);
    descendants.overdueCents = cents(res.overdueTotal);
    descendants.gradeDueCents = Object.fromEntries(Object.entries(res.gradeDue).map(([g, v]) => [g, cents(v)]));
    descendants.statusCounts = res.statusCount;
    descendants.self = res.self
      ? { people: res.self.people, dueCents: cents(res.self.dueTotal), overdueCents: cents(res.self.overdueTotal) }
      : null;
  }
}
