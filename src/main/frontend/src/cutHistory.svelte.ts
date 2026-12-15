// Each pool member's cut as it stood at the end of every period whose to-date is on or before the sheet's
// today: the pools, their members, the pot and the people's holds and retirements read as the sheet stood at
// the end of the period's to-date (the server's as-of view), with that day standing in for the sheet's today.
import { getJson } from './api/http';
import { session } from './session.svelte';
import { cutsOfPools, money, type CutContext } from './cuts.svelte';
import type { Pool } from './pools.svelte';
import type { Period } from './periods.svelte';

/** The cuts at the end of each past period (by period name, then pool name, then member key). */
export const cutHistory = $state<{ sheet: string | null; byPeriod: Record<string, Record<string, Record<string, string>>> }>({
  sheet: null,
  byPeriod: {},
});

let generation = 0;

/** The pools and cuts of `sheet` as it stood at the end of `day`. */
async function cutsAt(sheet: string, day: string): Promise<Record<string, Record<string, string>>> {
  const base = `/api/sheets/${encodeURIComponent(sheet)}`;
  const asof = `asof=${encodeURIComponent(day)}`;
  const [list, people, settings] = await Promise.all([
    getJson<Pool[]>(`${base}/pools?${asof}`),
    getJson<CutContext['people']>(`${base}/people?${asof}&user=${encodeURIComponent(session.user ?? '')}`),
    getJson<{ pot?: string | null }>(`${base}/settings?${asof}`),
  ]);
  const all = cutsOfPools(list, settings.pot ?? null, { people, today: day });
  const out: Record<string, Record<string, string>> = {};
  for (const [pool, cuts] of all) {
    const each: Record<string, string> = {};
    for (const [k, v] of cuts) each[k] = money(v);
    out[pool] = each;
  }
  return out;
}

/**
 * Re-read the cuts at the end of each of `periods` whose to-date is on or before `today` and that is open, one period after
 * another (each is a read of the sheet as of a day); a reply overtaken by a later reload is dropped.
 */
export async function loadCutHistory(sheet: string, today: string | null, periods: Period[]): Promise<void> {
  const mine = ++generation;
  if (cutHistory.sheet !== sheet) {
    cutHistory.sheet = sheet;
    cutHistory.byPeriod = {};
  }
  // A closed or soft-closed period shows the cuts fixed when it was closed (`Period.cuts`): none is read for it.
  const past = today === null ? [] : periods.filter((p) => p.to <= today && !p.closed && !p.soft);
  const byPeriod: Record<string, Record<string, Record<string, string>>> = {};
  for (const p of past) {
    byPeriod[p.name] = await cutsAt(sheet, p.to);
    if (mine !== generation) return;
  }
  if (session.sheet === sheet) {
    cutHistory.sheet = sheet;
    cutHistory.byPeriod = byPeriod;
  }
}
