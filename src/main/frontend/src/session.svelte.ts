// Who is signed in, which sheet is active and that sheet's today. Shared reactive state for the
// whole screen. Every date the screen uses (defaults, date-dependent decisions) is the sheet's
// today, never the real clock.
import { getJson, postJson, setUser } from './api/http';
import { loadPeople } from './people.svelte';
import { loadClaims, releaseLocks } from './claims.svelte';
import { loadRates } from './rates.svelte';
import { loadPeriods } from './periods.svelte';
import { loadRoles } from './roles.svelte';
import { loadDelegations } from './delegations.svelte';
import { loadSettings } from './settings.svelte';

type Sheet = { id: string; today: string; archived: boolean };

export const session = $state<{
  user: string | null;
  sheet: string | null;
  today: string | null;
  archived: boolean;
}>({
  user: null,
  sheet: null,
  today: null,
  archived: false,
});

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string }>('/api/signin', { name });
  setUser(res.name);
  session.user = res.name;
  session.sheet = null;
  session.today = null;
  session.archived = false;
}

export async function loadSheet(id: string): Promise<void> {
  const res = await getJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}`);
  session.sheet = res.id;
  session.today = res.today;
  session.archived = res.archived;
  await Promise.all([loadPeople(res.id), loadClaims(res.id), loadRates(res.id), loadPeriods(res.id), loadRoles(res.id), loadDelegations(res.id), loadSettings(res.id)]);
}

export async function setToday(today: string): Promise<void> {
  if (session.sheet === null) throw new Error('no sheet loaded');
  const res = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/today`, { today });
  if (res.id !== session.sheet) return;
  if (res.today !== session.today) releaseLocks(res.id);
  session.today = res.today;
}

/** A steward archives the active sheet: from then on every change to it is refused. */
export async function archiveSheet(): Promise<void> {
  if (session.sheet === null) throw new Error('no sheet loaded');
  const res = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {});
  if (res.id === session.sheet) session.archived = res.archived;
}
