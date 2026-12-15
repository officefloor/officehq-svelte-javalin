// Who is signed in, which sheet is active and that sheet's today. Shared reactive state for the
// whole screen. Every date the screen uses (defaults, date-dependent decisions) is the sheet's
// today, never the real clock.
import { getJson, postJson, setUser, setAsOfHeader, setPreviewHeader } from './api/http';
import { loadPeople } from './people.svelte';
import { loadClaims, releaseLocks } from './claims.svelte';
import { loadRates } from './rates.svelte';
import { loadPeriods } from './periods.svelte';
import { loadOpenings } from './openings.svelte';
import { loadRoles, loadMyRole } from './roles.svelte';
import { loadDelegations } from './delegations.svelte';
import { loadHolidays } from './holidays.svelte';
import { loadSettings } from './settings.svelte';
import { loadVoidReasons } from './voidReasons.svelte';
import { loadGrades } from './grades.svelte';
import { fetchNotes, showNotes } from './notes.svelte';
import { loadPools } from './pools.svelte';
import { loadCrews } from './crews.svelte';
import { loadPlans } from './plans.svelte';
import { loadTemplates } from './templates.svelte';
import { loadDescendants } from './consolidated.svelte';
import { useLocale } from './locale.svelte';
import { loadColumns } from './columns.svelte';

type Sheet = { id: string; today: string; archived: boolean; lastBatch?: number | null };

export const session = $state<{
  user: string | null;
  sheet: string | null;
  /** The sheet whose data the screen holds in full: set once every list of a load has arrived. */
  loaded: string | null;
  today: string | null;
  archived: boolean;
  /** The number of the sheet's last settle batch (bulk settle); null when there has been none. */
  lastBatch: number | null;
  /** The date this user's screen is shown as of (null: as the sheet stands). */
  asOf: string | null;
  /** The date this user's screen shows its figures as if it were the sheet's today (null: none). */
  preview: string | null;
}>({
  user: null,
  sheet: null,
  loaded: null,
  today: null,
  archived: false,
  lastBatch: null,
  asOf: null,
  preview: null,
});

/** The today the screen's figures are worked out on: the preview date while one is set, otherwise
 *  the sheet's today. Every change, and every default a change takes, uses session.today. */
export function shownToday(): string | null {
  return session.preview ?? session.today;
}

export async function signIn(name: string): Promise<void> {
  const res = await postJson<{ name: string; locale?: string }>('/api/signin', { name });
  setUser(res.name);
  useLocale(res.locale);
  session.user = res.name;
  session.sheet = null;
  session.loaded = null;
  session.today = null;
  session.archived = false;
  session.lastBatch = null;
  setAsOf(null);
  setPreviewHeader(null);
  session.preview = null;
}

/**
 * Shows this user's screen as of a date (null: as the sheet stands), re-reading the active sheet.
 * Only this screen is affected.
 */
export async function showAsOf(date: string | null): Promise<void> {
  setAsOfHeader(date);
  try {
    if (session.sheet !== null) await loadSheet(session.sheet);
  } finally {
    // shown once the screen holds the sheet as of it
    session.asOf = date;
  }
}

/**
 * Shows this user's screen as if the sheet's today were a date (null: clears it), re-reading the
 * active sheet. Only this screen is affected; nothing is changed.
 */
export async function showPreview(date: string | null): Promise<void> {
  setPreviewHeader(date);
  try {
    if (session.sheet !== null) await loadSheet(session.sheet);
  } finally {
    session.preview = date;
  }
}

function setAsOf(date: string | null): void {
  setAsOfHeader(date);
  session.asOf = date;
}

export async function loadSheet(id: string): Promise<void> {
  // the notes arrive with the sheet: its list is whole once the sheet shows as loaded
  const [res, noteList] = await Promise.all([getJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}`), fetchNotes(id)]);
  showNotes(res.id, noteList);
  session.sheet = res.id;
  session.loaded = null;
  session.today = res.today;
  session.archived = res.archived;
  session.lastBatch = res.lastBatch ?? null;
  await Promise.all([loadPeople(res.id), loadClaims(res.id), loadRates(res.id), loadPeriods(res.id), loadOpenings(res.id), loadRoles(res.id), loadDelegations(res.id), loadHolidays(res.id), loadVoidReasons(res.id), loadGrades(res.id), loadTemplates(res.id), loadPools(res.id), loadCrews(res.id), loadPlans(res.id), loadSettings(res.id), loadDescendants(res.id), loadColumns(res.id)]);
  // shown as loaded only once the screen holds all of it (and no later load has started since)
  if (session.sheet === res.id) session.loaded = res.id;
}

export async function setToday(today: string): Promise<void> {
  if (session.sheet === null) throw new Error('no sheet loaded');
  const res = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/today`, { today });
  if (res.id !== session.sheet) return;
  if (res.today !== session.today) releaseLocks(res.id);
  session.today = res.today;
  // a delegation may start or end with the new today
  await loadMyRole(res.id).catch(() => {});
}

/** A steward archives the active sheet: from then on every change to it is refused. */
export async function archiveSheet(): Promise<void> {
  if (session.sheet === null) throw new Error('no sheet loaded');
  const res = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {});
  if (res.id === session.sheet) session.archived = res.archived;
}

/** A steward clones the active sheet to another id, one never used; resolves to the clone's id. */
export async function cloneSheet(to: string): Promise<string> {
  if (session.sheet === null) throw new Error('no sheet loaded');
  const res = await postJson<{ from: string; to: string }>(
    `/api/sheets/${encodeURIComponent(session.sheet)}/clone`,
    { to },
  );
  return res.to;
}
