// The people on the active sheet, in the order they were added.
import { getJson, postJson, HttpError } from '../api/http';
import { claims, claimSelection, fetchClaims, fetchClaimLocks, usedTags, fetchUsedTags, type Claim } from './claims.svelte';
import { rates, fetchRates, fetchInherited } from './rates.svelte';
import { periods, fetchPeriods } from './periods.svelte';
import { holidays, fetchHolidays } from './holidays.svelte';
import { retiredGrades, fetchRetiredGrades } from './retiredGrades.svelte';
import { voidReasons, fetchVoidReasons } from './voidReasons.svelte';
import { notes, fetchNotes } from './notes.svelte';
import { templates, fetchTemplates } from './templates.svelte';
import { plans, fetchPlans } from './plans.svelte';
import { pools, fetchPools, type PoolMember } from './pools.svelte';
import { crews, fetchCrews } from './crews.svelte';
import { settings, fetchSettings, fetchRoles, fetchDelegations } from './settings.svelte';
import { descendants, clearDescendants, fetchDescendants } from './descendants.svelte';
import { view } from './view.svelte';
import { sheetToday } from './session.svelte';

import { BUILT_IN_GRADES, GRADES, type Grade, fetchGrades, showGrades } from './sheetGrades.svelte';

export { GRADES, type Grade };

export interface Person {
  id: number;
  name: string;
  /** The grade in force on the sheet's today when the server sent the person. */
  grade: Grade;
  /** Every grade recorded for the person, each in force from its from-date (null: from the
   *  beginning of time), earliest first. */
  grades: { grade: Grade; from: string | null }[];
  /** The version of the stored values; a save sends back the version its editor loaded. */
  version: number;
  /** How many statements the person has had. */
  statements: number;
  /** The last statement's due-total ("n/a" when it had none); null before the first statement. */
  statedTotal: string | null;
  /** The sheet's today when the last statement was taken; null before the first statement. */
  statedOn: string | null;
  /** Every statement still standing, oldest first by date (then in the order taken): its date
   *  and due-total ("n/a" when it had none). A merge or transfer brings the other's in among them. */
  statementLines: { on: string; dueTotal: string }[];
  /** The date the person is retired from; null when not retired. A person with a date counts as
   *  retired at once, whatever the date. */
  retiredFrom: string | null;
  /** The person's past retirements, in the order they were unretired: from `from` to the day they
   *  were unretired, `to`. No claim of theirs may be dated strictly between the two. */
  retirements: Retirement[];
  /** One line per SNAPSHOT written for the person, oldest first: the day being left and their
   *  due-total as it stood ("n/a": none). */
  snapshots: SnapshotLine[];
  /** Whether the person has any hold. */
  held: boolean;
  /** Every hold of the person, in the order made: from `from` to `to` inclusive (null: open-ended).
   *  Their OPEN claims dated within one, and not bound by a statement, count in no total. */
  holds: Hold[];
  /** The ids of the people the person has named as their patrons. */
  patrons: number[];
  /** The person's own terms (whole days), first for the due-by of their new claims; null: none. */
  terms: number | null;
  /** The person's contact, trimmed and lower-cased; null: none. */
  contact: string | null;
  /** The person's tags: trimmed, lower-cased, without repeats, sorted and comma separated (no
   *  spaces); null: none. */
  tags: string | null;
  /** The person's aliases, sorted as names are compared (ignoring case and surrounding spaces). */
  aliases: string[];
  /** Whether the person's name or an alias is used on another sheet of the sheet's tree. */
  clashing: boolean;
  /** The id of the sheet the person was transferred from; null: they did not arrive by a transfer. */
  origin: string | null;
}

export interface SnapshotLine {
  day: string;
  dueTotal: string;
}

export interface Retirement {
  from: string;
  to: string;
}

export interface Hold {
  from: string;
  to: string | null;
}

/** Whether `date` is within one of the person's holds. */
export function heldOn(person: Person, date: string): boolean {
  return person.holds.some((h) => h.from <= date && (h.to === null || date <= h.to));
}

/** Whether a pool member is retired now: a person on the sheet by their record, else as the server sent it. */
export function poolMemberRetired(m: PoolMember): boolean {
  const p = people.list.find((x) => x.id === m.personId);
  return p ? isRetired(p) : m.retired;
}

/** Whether a pool member is a person with a hold in force on the sheet's today. */
export function poolMemberHeld(m: PoolMember): boolean {
  if (m.personId === null) return false;
  const p = people.list.find((x) => x.id === m.personId);
  return p ? heldOn(p, sheetToday()) : false;
}

export function isRetired(person: Person): boolean {
  return person.retiredFrom !== null;
}

/** A save refused because someone else saved the person since the editor loaded it; `current` is
 *  the person as stored now (already put on the list). */
export class StaleEdit extends Error {
  constructor(readonly current: Person) {
    super('The person was changed by someone else.');
  }
}

/** `quickAdded`: the ids of the people the signed-in user quick-added on this screen since the
 *  sheet was loaded; a restricted user is shown them until the sheet is loaded again. */
export const people = $state({ sheet: '', list: [] as Person[], quickAdded: [] as number[] });

/** The ids of the people the signed-in user watches on the active sheet. */
export const watches = $state({ sheet: '', ids: [] as number[] });

/** Whether the signed-in user watches the person. */
export function isWatched(person: Person): boolean {
  return watches.sheet === people.sheet && watches.ids.includes(person.id);
}

/** Re-read the people the signed-in user watches on the sheet. */
export async function loadWatches(sheet: string): Promise<void> {
  const ids = await getJson<number[]>(`/api/sheets/${encodeURIComponent(sheet)}/watches`);
  if (people.sheet === sheet) {
    watches.sheet = sheet;
    watches.ids = ids;
  }
}

/** A steward's flag on a person: a reason, in force while the sheet's today is on or before `until`. */
export interface Flag {
  personId: number;
  reason: string;
  until: string;
}

/** Every flag on the active sheet, in force or not. */
export const flags = $state({ sheet: '', list: [] as Flag[] });

/** The reason of the person's flag while it is in force on the sheet's today; '' when none is. */
export function flagReason(person: Person): string {
  if (flags.sheet !== people.sheet) return '';
  const f = flags.list.find((x) => x.personId === person.id);
  return f && sheetToday() <= f.until ? f.reason : '';
}

/** A person's approver: a user who may approve or reject the person's PENDING claims as a steward may. */
export interface Approver {
  personId: number;
  user: string;
}

/** Every approver on the active sheet. */
export const approvers = $state({ sheet: '', list: [] as Approver[] });

/** The user name of the person's approver; '' when they have none. */
export function approverOf(person: Person): string {
  if (approvers.sheet !== people.sheet) return '';
  return approvers.list.find((x) => x.personId === person.id)?.user ?? '';
}

/** Sets the person's approver, replacing any they had (blank removes it). */
export async function setApprover(id: number, user: string): Promise<void> {
  const sheet = people.sheet;
  const list = await postJson<Approver[]>(`${base(sheet)}/${id}/approver`, { user });
  if (people.sheet === sheet) {
    approvers.sheet = sheet;
    approvers.list = list;
  }
}

/** A steward flags the person with a reason until a date, replacing any flag they had. */
export async function flagPerson(id: number, reason: string, until: string): Promise<void> {
  const sheet = people.sheet;
  const list = await postJson<Flag[]>(`${base(sheet)}/${id}/flag`, { reason, until });
  if (people.sheet === sheet) {
    flags.sheet = sheet;
    flags.list = list;
  }
}

/** The signed-in user starts (true) or stops (false) watching the person. */
export async function watchPerson(id: number, on: boolean): Promise<void> {
  const sheet = people.sheet;
  const ids = await postJson<number[]>(`${base(sheet)}/${id}/watch`, { on });
  if (people.sheet === sheet) {
    watches.sheet = sheet;
    watches.ids = ids;
  }
}

/** This screen's choice to list retired people too: off when the screen opens, and left as it is
 *  by loading a sheet. */
export const peopleView = $state({ showRetired: false });

/** What the people list can be sorted by on the screen; "added" is the list's own order. */
export type PeopleSort = 'added' | 'name' | 'grade' | 'due-total';
export const PEOPLE_SORTS: PeopleSort[] = ['added', 'name', 'grade', 'due-total'];

/** Each signed-in user's choice of sort on this screen, by user name. Sorting changes only the
 *  order the rows are shown in: positions, totals and every action in list order are unaffected. */
export const peopleSort = $state({ byUser: {} as Record<string, PeopleSort> });

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

/** Re-read the sheet's people, their claims, the rates, the periods and the holidays from the store; a reply for a sheet no longer
 *  active is dropped. */
let loads = 0;

export async function loadPeople(sheet: string): Promise<void> {
  // Only the latest load is shown (a load for another sheet, or as of another date, may still answer).
  const load = ++loads;
  people.sheet = sheet;
  people.list = [];
  people.quickAdded = [];
  claims.sheet = sheet;
  claims.list = [];
  claims.locks = {};
  usedTags.list = [];
  claimSelection.ids = [];
  personSelection.ids = [];
  rates.sheet = sheet;
  rates.list = [];
  rates.inherited = [];
  periods.sheet = sheet;
  periods.list = [];
  holidays.sheet = sheet;
  holidays.list = [];
  retiredGrades.sheet = sheet;
  retiredGrades.list = [];
  showGrades(sheet, BUILT_IN_GRADES);
  voidReasons.sheet = sheet;
  voidReasons.list = [];
  notes.sheet = sheet;
  notes.list = [];
  templates.sheet = sheet;
  templates.list = [];
  plans.sheet = sheet;
  plans.list = [];
  pools.sheet = sheet;
  pools.list = [];
  crews.sheet = sheet;
  crews.list = [];
  settings.sheet = sheet;
  settings.values = {};
  settings.starting = {};
  settings.dated = {};
  settings.versions = [];
  settings.roles = [];
  settings.delegations = [];
  watches.sheet = '';
  watches.ids = [];
  flags.sheet = '';
  flags.list = [];
  approvers.sheet = '';
  approvers.list = [];
  clearDescendants(sheet);
  const [list, claimList, rateList, periodList, settingValues, roleList, watchIds, delegationList, lockList, holidayList, tagList, voidReasonList, templateList, planList, poolList, crewList, inheritedList, descendantTotals, flagList, noteList, approverList, retiredGradeList, gradeList] = await Promise.all([
    getJson<Person[]>(base(sheet)),
    fetchClaims(sheet),
    fetchRates(sheet),
    fetchPeriods(sheet),
    fetchSettings(sheet),
    fetchRoles(sheet),
    getJson<number[]>(`/api/sheets/${encodeURIComponent(sheet)}/watches`),
    fetchDelegations(sheet),
    fetchClaimLocks(sheet),
    fetchHolidays(sheet),
    fetchUsedTags(sheet),
    fetchVoidReasons(sheet),
    fetchTemplates(sheet),
    fetchPlans(sheet),
    fetchPools(sheet),
    fetchCrews(sheet),
    fetchInherited(sheet),
    fetchDescendants(sheet),
    getJson<Flag[]>(`/api/sheets/${encodeURIComponent(sheet)}/flags`),
    fetchNotes(sheet),
    getJson<Approver[]>(`/api/sheets/${encodeURIComponent(sheet)}/approvers`),
    fetchRetiredGrades(sheet),
    fetchGrades(sheet),
  ]);
  if (people.sheet !== sheet || load !== loads) return;
  claims.list = claimList;
  claims.locks = lockList;
  usedTags.list = tagList;
  rates.list = rateList;
  rates.inherited = inheritedList;
  periods.list = periodList;
  holidays.list = holidayList;
  retiredGrades.list = retiredGradeList;
  showGrades(sheet, gradeList);
  voidReasons.list = voidReasonList;
  notes.list = noteList;
  templates.list = templateList;
  plans.list = planList;
  pools.list = poolList;
  crews.list = crewList;
  settings.values = settingValues.values;
  settings.starting = settingValues.starting;
  settings.dated = settingValues.dated;
  settings.versions = settingValues.versions ?? [];
  settings.roles = roleList;
  settings.delegations = delegationList;
  watches.sheet = sheet;
  watches.ids = watchIds;
  flags.sheet = sheet;
  flags.list = flagList;
  approvers.sheet = sheet;
  approvers.list = approverList;
  descendants.totals = descendantTotals;
  people.list = list;
}

/** Adds a person with their own terms (from `termsFrom`; blank: from the beginning of time),
 *  contact and tags (comma separated; blank: none). */
export async function addPerson(
  name: string,
  grade: Grade,
  terms: string,
  contact: string,
  tags: string,
  termsFrom = '',
): Promise<void> {
  const sheet = people.sheet;
  const added = await postJson<Person>(base(sheet), { name, grade, terms, termsFrom, contact, tags });
  if (people.sheet === sheet) people.list.push(added);
}

function replace(person: Person): void {
  const i = people.list.findIndex((p) => p.id === person.id);
  if (i >= 0) people.list[i] = person;
}

/** Saves a person against the version its editor loaded, recording the grade from `gradeFrom`
 *  (blank: the sheet's today; with the grade left as the row showed it, records no grade) and their
 *  own terms from `termsFrom` (blank: from the beginning of time; then, left as the row showed
 *  them, records no terms), contact and tags (blank: none); rejects
 *  with StaleEdit when someone else saved the person since. */
export async function updatePerson(
  id: number,
  name: string,
  grade: Grade,
  gradeFrom: string,
  terms: string,
  contact: string,
  tags: string,
  version: number,
  termsFrom = '',
): Promise<void> {
  const sheet = people.sheet;
  let saved: Person;
  try {
    saved = await postJson<Person>(`${base(sheet)}/${id}`, { name, grade, gradeFrom, terms, termsFrom, contact, tags, version });
  } catch (e) {
    const body = e instanceof HttpError ? (e.body as { error?: string; current?: Person } | null) : null;
    if (body?.error === 'stale' && body.current) {
      if (people.sheet === sheet) replace(body.current);
      throw new StaleEdit(body.current);
    }
    throw e;
  }
  if (people.sheet === sheet) replace(saved);
}

/** The people ticked for a bulk action, by id. */
export const personSelection = $state({ ids: [] as number[] });

export function setPersonSelected(id: number, selected: boolean): void {
  const has = personSelection.ids.includes(id);
  if (selected && !has) personSelection.ids.push(id);
  else if (!selected && has) personSelection.ids = personSelection.ids.filter((x) => x !== id);
}

/** Gives every given person `grade` from `from` (blank: the sheet's today), each as the person
 *  form's save would, in list order; resolves to how many were changed. */
export async function bulkGradePeople(ids: number[], grade: Grade, from: string): Promise<number> {
  const sheet = people.sheet;
  const done = await postJson<{ graded: number; people: Person[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/people-bulk/grade`,
    { ids, grade, from },
  );
  if (people.sheet === sheet) done.people.forEach(replace);
  return done.graded;
}

/** Retires every given person from `date` (blank: the sheet's today), each as the row's retire
 *  would, in list order; resolves to how many were retired. */
export async function bulkRetirePeople(ids: number[], date: string): Promise<number> {
  const sheet = people.sheet;
  const done = await postJson<{ retired: number; people: Person[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/people-bulk/retire`,
    { ids, date },
  );
  if (people.sheet === sheet) done.people.forEach(replace);
  return done.retired;
}

/** Adds the hold from `from` (blank: the sheet's today) to `to` (blank: open-ended) to every given
 *  person, each as the row's hold would, in list order; resolves to how many were held. */
export async function bulkHoldPeople(ids: number[], from: string, to: string): Promise<number> {
  const sheet = people.sheet;
  const done = await postJson<{ held: number; people: Person[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/people-bulk/hold`,
    { ids, from, to },
  );
  if (people.sheet === sheet) done.people.forEach(replace);
  return done.held;
}

/** Records `grade` for the person from the sheet's today, as the person form's save would. */
export async function gradePerson(id: number, grade: Grade): Promise<void> {
  const sheet = people.sheet;
  const graded = await postJson<Person>(`${base(sheet)}/${id}/grade`, { grade });
  if (people.sheet === sheet) replace(graded);
}

/** Retires the person from `date` (blank: the sheet's today). */
export async function retirePerson(id: number, date: string): Promise<void> {
  const sheet = people.sheet;
  const retired = await postJson<Person>(`${base(sheet)}/${id}/retire`, { date });
  if (people.sheet === sheet) replace(retired);
}

/** Unretires the person on the sheet's today, keeping their retirement as a past one. */
export async function unretirePerson(id: number): Promise<void> {
  const sheet = people.sheet;
  const unretired = await postJson<Person>(`${base(sheet)}/${id}/unretire`, {});
  if (people.sheet === sheet) replace(unretired);
}

/** Moves the person one place up or down the list, swapping with their neighbour; the people are
 *  re-read in their new order. */
export async function movePerson(id: number, direction: 'up' | 'down'): Promise<void> {
  const sheet = people.sheet;
  const list = await postJson<Person[]>(`${base(sheet)}/${id}/move`, { direction });
  if (people.sheet === sheet) people.list = list;
}

/** Adds a hold to the person from `from` (blank: the sheet's today) to `to` (blank: open-ended). */
export async function holdPerson(id: number, from: string, to: string): Promise<void> {
  const sheet = people.sheet;
  const saved = await postJson<Person>(`${base(sheet)}/${id}/hold`, { from, to });
  if (people.sheet === sheet) replace(saved);
}

/** Names the person `patronId` as one of the person's patrons. */
export async function addPatron(id: number, patronId: number): Promise<void> {
  const sheet = people.sheet;
  const saved = await postJson<Person>(`${base(sheet)}/${id}/patrons`, { patron: patronId });
  if (people.sheet === sheet) replace(saved);
}

/** Gives the person an alias; refused when blank or equal, as names are compared, to any name or
 *  alias on the sheet. */
export async function addAlias(id: number, alias: string): Promise<void> {
  const sheet = people.sheet;
  const saved = await postJson<Person>(`${base(sheet)}/${id}/aliases`, { alias });
  if (people.sheet === sheet) replace(saved);
}

/** Takes the person's statement: their counting claims are bound to their figures as of now, or,
 *  given `asOf` (yyyy-mm-dd, on or before the sheet's today), as they stood at the end of that date. */
export async function takeStatement(id: number, asOf = ''): Promise<void> {
  const sheet = people.sheet;
  const taken = await postJson<{ person: Person; claims: Claim[] }>(`${base(sheet)}/${id}/statement`,
    asOf ? { asOf } : {});
  if (people.sheet !== sheet) return;
  for (const claim of taken.claims) {
    const i = claims.list.findIndex((c) => c.id === claim.id);
    if (i >= 0) claims.list[i] = claim;
  }
  replace(taken.person);
}

/** Cancels the person's last statement: the claims it bound are live again. */
export async function cancelStatement(id: number): Promise<void> {
  const sheet = people.sheet;
  const done = await postJson<{ person: Person; claims: Claim[] }>(`${base(sheet)}/${id}/statement/cancel`, {});
  if (people.sheet !== sheet) return;
  for (const claim of done.claims) {
    const i = claims.list.findIndex((c) => c.id === claim.id);
    if (i >= 0) claims.list[i] = claim;
  }
  replace(done.person);
}

/** Quick-adds a DRAFT claim of `amount`, dated the sheet's today, for the person named `name` —
 *  added first with grade A when the sheet has no one of that name. One change: a refusal rejects
 *  and stores nothing. */
export async function quickAdd(name: string, amount: string): Promise<void> {
  const sheet = people.sheet;
  const added = await postJson<{ person: Person; personAdded: boolean; claim: Claim }>(
    `/api/sheets/${encodeURIComponent(sheet)}/quick-add`,
    { name, amount },
  );
  if (people.sheet !== sheet) return;
  if (added.personAdded) {
    people.list.push(added.person);
    people.quickAdded.push(added.person.id);
  }
  claims.list.unshift(added.claim);
}

/** Merges the person into `intoId`: their claims, aliases, patrons and pool memberships go to the
 *  other and they leave the sheet. The people, claims, pools and watches are re-read once done. */
export async function mergePerson(id: number, intoId: number): Promise<void> {
  const sheet = people.sheet;
  await postJson<Person>(`${base(sheet)}/${id}/merge`, { into: intoId });
  await reloadAfterLeaving(sheet);
}

/** Undoes the last merge into the person: the merged person comes back at the end of the list with
 *  the claims and aliases that came from them. The people, claims, pools and watches are re-read once
 *  done. */
export async function undoMerge(id: number): Promise<void> {
  const sheet = people.sheet;
  await postJson<unknown>(`${base(sheet)}/${id}/merge/undo`, {});
  await reloadAfterLeaving(sheet);
}

/** Transfers the person to the sheet `toSheet`: they arrive there with their grades, terms, contact,
 *  aliases and claims, and leave this sheet entirely. The people, claims, pools and watches are
 *  re-read once done. */
export async function transferPerson(id: number, toSheet: string): Promise<void> {
  const sheet = people.sheet;
  await postJson<unknown>(`${base(sheet)}/${id}/transfer`, { to: toSheet });
  await reloadAfterLeaving(sheet);
}

/** Undoes the transfer that brought the person to this sheet (only on the sheet's today they
 *  arrived): they are transferred back to the sheet they came from. The people, claims, pools and
 *  watches are re-read once done. */
export async function undoTransfer(id: number): Promise<void> {
  const sheet = people.sheet;
  await postJson<unknown>(`${base(sheet)}/${id}/transfer-undo`, {});
  await reloadAfterLeaving(sheet);
}

/** Re-reads what a person leaving the sheet changed: its people, claims, pools and watches. */
async function reloadAfterLeaving(sheet: string): Promise<void> {
  if (people.sheet !== sheet) return;
  const [list, claimList, poolList, crewList, watchIds] = await Promise.all([
    getJson<Person[]>(base(sheet)),
    fetchClaims(sheet),
    fetchPools(sheet),
    fetchCrews(sheet),
    getJson<number[]>(`/api/sheets/${encodeURIComponent(sheet)}/watches`),
  ]);
  if (people.sheet !== sheet) return;
  claims.list = claimList;
  pools.list = poolList;
  crews.list = crewList;
  watches.sheet = sheet;
  watches.ids = watchIds;
  claimSelection.ids = claimSelection.ids.filter((cid) => claimList.some((c) => c.id === cid));
  personSelection.ids = personSelection.ids.filter((pid) => list.some((p) => p.id === pid));
  people.list = list;
}

/** Imports pasted lines of name,grade,terms,contact, or none: a line naming a person on the sheet
 *  (by name or alias) updates them as the person form would, any other adds one; resolves to how
 *  many were added and how many updated. */
export async function importPeople(text: string): Promise<{ added: number; updated: number }> {
  const sheet = people.sheet;
  const done = await postJson<{ added: number; updated: number; people: Person[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/people-import`,
    { text },
  );
  if (people.sheet === sheet) {
    for (const p of done.people) {
      if (people.list.some((q) => q.id === p.id)) replace(p);
      else people.list.push(p);
    }
  }
  return { added: done.added, updated: done.updated };
}

/** A steward merges grade `from` into `into`: everyone whose grade in force today is `from` is
 *  given `into` from the sheet's today, as the person form's save would; resolves to how many. */
export async function mergeGrades(from: Grade, into: Grade): Promise<number> {
  const sheet = people.sheet;
  const done = await postJson<{ merged: number; people: Person[] }>(
    `/api/sheets/${encodeURIComponent(sheet)}/grades/merge`,
    { from, into },
  );
  if (people.sheet === sheet) done.people.forEach(replace);
  return done.merged;
}
