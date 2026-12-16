// Who is signed in and which sheet is active, shared by every component.
import { postJson, setActingUser } from './api/http';
import { people, loadPeople, releaseClaimLocks } from './people.svelte';
import { rates, loadRates } from './rates.svelte';
import { periods, loadPeriods } from './periods.svelte';
import { loadSettings, clearSettings } from './settings.svelte';
import { loadDelegations, clearDelegations } from './delegations.svelte';

export const session = $state<{ user: string | null; sheet: string | null; today: string | null; archived: boolean }>({
  user: null,
  sheet: null,
  today: null,
  archived: false,
});

type SheetResponse = { id: string; today: string; archived: boolean };

/** Sign in by name; there is no password. */
export function signIn(name: string): void {
  const user = name.trim();
  if (!user) throw new Error('Enter a name to sign in.');
  session.user = user;
  setActingUser(user);
  session.sheet = null;
  session.today = null;
  session.archived = false;
  people.list = [];
  rates.list = [];
  periods.list = [];
  clearSettings();
  clearDelegations();
}

/** Load a sheet by id; an id never used before starts an empty sheet. */
export async function loadSheet(id: string): Promise<void> {
  const sheet = id.trim();
  if (!sheet) throw new Error('Enter a sheet id.');
  const res = await postJson<SheetResponse>(`/api/sheets/${encodeURIComponent(sheet)}/load`, {});
  await Promise.all([loadPeople(res.id), loadRates(res.id), loadPeriods(res.id), loadSettings(res.id), loadDelegations(res.id)]);
  session.sheet = res.id;
  session.today = res.today;
  session.archived = res.archived;
}

/** Change the active sheet's today: the date every date decision and default date uses. */
export async function setToday(date: string): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  const value = date.trim();
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) throw new Error('Enter today as a date (YYYY-MM-DD).');
  const res = await postJson<SheetResponse>(`/api/sheets/${encodeURIComponent(session.sheet)}/today`, { date: value });
  // A new today may have auto closed periods past their grace days.
  await loadPeriods(session.sheet);
  if (res.today !== session.today) releaseClaimLocks();
  session.today = res.today;
}

/** Archive the active sheet (a steward only): everything stays visible and every change is refused. */
export async function archiveSheet(): Promise<void> {
  if (session.sheet === null) throw new Error('Load a sheet first.');
  const res = await postJson<SheetResponse>(`/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {});
  session.archived = res.archived;
}
