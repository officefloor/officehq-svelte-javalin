// The figures of the active sheet's descendants (its children, the sheets naming it as their
// parent, their children, and so on), each as that sheet shows them, added up; as of the screen's
// as-of date when it has one (each sheet as it stood at the end of that day). Shared reactive state.
import { getJson } from './api/http';
import { session } from './session.svelte';

export type PersonFigures = { keys: string[]; dueCents: bigint | null; overdueCents: bigint;
  settledCents: bigint; openCents: bigint; cutCents: bigint };

export const descendants = $state({ sheet: '', people: 0, dueCents: 0n, overdueCents: 0n,
  // How many of the descendants' counting claims are overdue (as each sheet's rollup counts them).
  overdueCount: 0,
  // Per grade, the descendants' due-totals of the people on it (retired left out), added up; per
  // status, how many of their claims have it.
  gradeDueCents: {} as Record<string, bigint>, statusCounts: {} as Record<string, number>,
  // Each of the descendants' people: the keys their name and aliases are compared by (lower-cased),
  // their due-total (null when n/a), overdue-total, settled-total, open-total and cut total.
  persons: [] as PersonFigures[],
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
    descendants.overdueCount = 0;
    descendants.gradeDueCents = {};
    descendants.statusCounts = {};
    descendants.persons = [];
    descendants.self = null;
  }
  if (!sheet) return;
  type Figures = { people: number; dueTotal: string; overdueTotal: string };
  const res = await getJson<Figures & { overdueCount: number; gradeDue: Record<string, string>; statusCount: Record<string, number>; self: Figures | null;
    persons: { keys: string[]; due: string | null; overdue: string; settled: string; open: string; cut: string }[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/descendants`);
  if (session.sheet === sheet) {
    descendants.people = res.people;
    descendants.dueCents = cents(res.dueTotal);
    descendants.overdueCents = cents(res.overdueTotal);
    descendants.overdueCount = res.overdueCount;
    descendants.gradeDueCents = Object.fromEntries(Object.entries(res.gradeDue).map(([g, v]) => [g, cents(v)]));
    descendants.statusCounts = res.statusCount;
    descendants.persons = res.persons.map((p) => ({
      keys: p.keys, dueCents: p.due === null ? null : cents(p.due), overdueCents: cents(p.overdue),
      settledCents: cents(p.settled), openCents: cents(p.open), cutCents: cents(p.cut) }));
    descendants.self = res.self
      ? { people: res.self.people, dueCents: cents(res.self.dueTotal), overdueCents: cents(res.self.overdueTotal) }
      : null;
  }
}

/** How many people the figures are of, counting once those whose names or aliases match (as names
 *  are compared): people sharing a key, directly or through others, are one person. */
export function distinctPeople(all: PersonFigures[]): number {
  const parent = all.map((_, i) => i);
  const find = (i: number): number => (parent[i] === i ? i : (parent[i] = find(parent[i])));
  const owner = new Map<string, number>();
  all.forEach((p, i) => {
    for (const key of p.keys) {
      const j = owner.get(key);
      if (j === undefined) owner.set(key, i);
      else parent[find(i)] = find(j);
    }
  });
  return all.filter((_, i) => find(i) === i).length;
}
