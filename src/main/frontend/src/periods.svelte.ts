// The periods of the active sheet, earliest first. Shared reactive state.
import { getJson, postJson } from './api/http';
import { session } from './session.svelte';
import { people, liveClaims } from './people.svelte';
import { claimsOf } from './claims.svelte';
import { claimDueCents, hundredths } from './rates.svelte';

/** A period: a name unique on the sheet, and a from and to date (yyyy-mm-dd), both inclusive.
 *  Once `closed`, its due-total is fixed at `closedTotal`, the figure it had when it was closed. */
export type Period = { id: number; name: string; from: string; to: string; closed: boolean; closedTotal: string | null };

export const periods = $state({ sheet: '', list: [] as Period[] });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/periods`;
}

/** Re-read the periods of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadPeriods(sheet: string): Promise<void> {
  if (periods.sheet !== sheet) {
    periods.sheet = sheet;
    periods.list = [];
  }
  if (!sheet) return;
  const list = await getJson<Period[]>(base(sheet));
  if (session.sheet === sheet) periods.list = list;
}

/** Adds a period; the store refuses a name in use, from after to, or dates overlapping another period. */
export async function addPeriod(name: string, from: string, to: string): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(base(sheet), { name, from, to }, session.user);
  if (session.sheet === sheet && !periods.list.some((x) => x.id === p.id)) {
    periods.list = [...periods.list, p].sort((a, b) => a.from.localeCompare(b.from));
  }
  return p;
}

/** Closes a period, fixing its due-total; the store refuses one already closed. */
export async function closePeriod(id: number): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`${base(sheet)}/${id}/close`, {}, session.user);
  if (session.sheet === sheet) periods.list = periods.list.map((x) => (x.id === p.id ? p : x));
  return p;
}

/** Reopens a closed period, making its due-total live again; only a steward may, and the store
 *  refuses one that is not closed. */
export async function reopenPeriod(id: number): Promise<Period> {
  const sheet = session.sheet;
  const p = await postJson<Period>(`${base(sheet)}/${id}/reopen`, {}, session.user);
  if (session.sheet === sheet) periods.list = periods.list.map((x) => (x.id === p.id ? p : x));
  return p;
}

/** The period whose dates contain `date`, or undefined when none does. */
export function periodOf(date: string): Period | undefined {
  return periods.list.find((p) => p.from <= date && date <= p.to);
}

/** A period's due-total: the dues of the claims that count (SETTLED, OPEN bound by a statement, and
 *  OPEN not dated within a hold) whose date falls in
 *  it, added up; a due that is n/a adds nothing. A closed period keeps the total it had when closed. */
export function periodDueCents(period: Period): bigint {
  if (period.closed && period.closedTotal !== null) return hundredths(period.closedTotal);
  let cents = 0n;
  for (const person of people.list) {
    for (const c of liveClaims(person, claimsOf(person.id))) {
      if (period.from <= c.date && c.date <= period.to) {
        cents += claimDueCents(c, person) ?? 0n;
      }
    }
  }
  return cents;
}
