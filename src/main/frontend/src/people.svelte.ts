// The people on the active sheet, in list order (their positions; a new person goes at the end). Shared reactive state.
import { getJson, postJson, HttpError } from './api/http';
import { claims, loadClaims, isDeferred, noteTags, type Claim } from './claims.svelte';
import { session, figureDay } from './session.svelte';
import { loadPools } from './pools.svelte';
import { loadCrews } from './crews.svelte';
import { SvelteSet } from 'svelte/reactivity';

/** A grade's code: one to three capital letters. Every sheet has A, B and C; more can be added
 *  (the sheet's grades are `grades.list` in grades.svelte). */
export type Grade = string;
/** The grades every sheet has. */
export const GRADES: Grade[] = ['A', 'B', 'C'];
/** A person; `version` is raised by the store on every saved edit. `statementCount` is how many
 *  statements were taken; `statedTotal` (null when it was n/a, or before the first) and
 *  `statementDate` (yyyy-mm-dd) are those of the last one. */
/** A grade recorded for a person from `from` (yyyy-mm-dd) on; null is from the beginning of time. */
export type DatedGrade = { grade: Grade; from: string | null };

/** A person; `grades` are the grades recorded for them, earliest from-date first, and `grade` is the
 *  one in force on the sheet's today when the store answered (use gradeOn / gradeOf instead). */
export type Person = {
  id: number; name: string; grade: Grade | null; grades: DatedGrade[]; version: number;
  statementCount: number; statedTotal: string | null; statementDate: string | null;
  /** The date the person is retired from (yyyy-mm-dd); null while not retired. A person with a
   *  date set counts as retired at once, whatever the date. */
  retiredFrom: string | null;
  /** The person's own terms in days in force on the sheet's today; null when they have none (their grade's or the sheet's apply). */
  terms: number | null;
  /** The person's contact: trimmed and lower-cased, unique on the sheet; null for none. */
  contact: string | null;
  /** The person's tags: trimmed, lower-cased, without repeats, sorted (empty for none). A claim
   *  counts in a tag's total when it or its person carries the tag. */
  tags: string[];
  /** The reason of the person's flag while it is in force on the sheet's today (null otherwise):
   *  while it is, only a steward may open the person's claims. */
  flag: string | null;
  /** The person's approver: a user name who may approve or reject the person's PENDING claims as a
   *  steward may (the opener and the last editor still may not); null for none. */
  approver: string | null;
  /** The person's snapshot lines, one per SNAPSHOT written for them, oldest first, as
   *  "<the day being left> <due-total>" (empty for none). */
  snapshots?: string[];
  /** The person's statement lines, one per statement still standing, oldest first by date
   *  (statements a merge or transfer brought over among them), as "<statement date> <due-total>". */
  statements?: string[];
  /** The id of the sheet the person was transferred from; null for anyone not transferred in. */
  transferredFrom: string | null;
  /** The person's holds, earliest from-date first: their OPEN claims dated within one (and not
   *  bound by a statement) count in no live total. */
  holds: Hold[];
  /** The person's past retirements, earliest from-date first: each from the date they were retired
   *  from to the day they were unretired. A claim dated after its from and before its to is refused. */
  retirements: Retirement[];
  /** The ids of the other people on the sheet this person has named as their patrons. */
  patrons: number[];
  /** The other names the person goes by, sorted as names are compared (ignoring case). Like names,
   *  unique on the sheet; the quick-add bar and the paste box find the person by them too. */
  aliases: string[];
  /** Whether the person's name or an alias is already used on another sheet of the sheet's tree
   *  (its ancestors and descendants): then every edit through the person form is refused until it
   *  renames them to a name that clashes nowhere. */
  clashing: boolean;
  /** Whether the signed-in user watches the person. */
  watched: boolean;
};

/** A hold from `from` to `to` (yyyy-mm-dd, both inclusive); a null `to` runs on without end. */
export type Hold = { from: string; to: string | null };

/** A past retirement from `from` to `to` (yyyy-mm-dd), the day the person was unretired. */
export type Retirement = { from: string; to: string };

/** Whether the person has reached their retirement date: the sheet's today on or after it. Their
 *  OPEN and PENDING claims (unless bound by a statement) then count in no live total. */
export function retiredNow(person: Person): boolean {
  const day = figureDay();
  return person.retiredFrom !== null && !!day && person.retiredFrom <= day;
}

/** The person's grade in force on `date` (yyyy-mm-dd): the one recorded with the latest from-date
 *  on or before it, or undefined when none is. */
export function gradeOn(person: Person, date: string): Grade | undefined {
  let found: DatedGrade | undefined;
  for (const g of person.grades) {
    if (g.from === null || g.from <= date) {
      if (!found || (g.from !== null && (found.from === null || g.from > found.from))) found = g;
    }
  }
  return found?.grade;
}

/** The person's grade in force on the sheet's today (the preview date while one is set), as figures show it. */
export function gradeOf(person: Person): Grade | undefined {
  return gradeOn(person, figureDay());
}

/** The person's grade in force on the sheet's real today, preview or not: the one a change starts from. */
export function gradeNow(person: Person): Grade | undefined {
  return gradeOn(person, session.today);
}

/** The person's name as the screen shows it: "name (grade in force on the sheet's today)", or
 *  the plain name while no grade is in force. Selects, exports and audit lines use the plain name. */
export function displayName(person: Person): string {
  const grade = gradeOf(person);
  return grade ? `${person.name} (${grade})` : person.name;
}

/** The screen's "show retired" toggle: off when the screen opens, left as it is by loading a sheet. */
export const view = $state({ showRetired: false, sortBy: 'added' as SortKey });

/** The keys the people list can be sorted by on the screen: added is list order. */
export type SortKey = 'added' | 'name' | 'grade' | 'due-total';
export const SORT_KEYS: SortKey[] = ['added', 'name', 'grade', 'due-total'];

/** Retires the person from `date` (blank: the sheet's today). */
export async function retirePerson(id: number, date: string): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/retire`, { date }, session.user);
  replace(sheet, p);
  return p;
}

/** Gives the person `grade` from the sheet's today, as the person form would. The
 *  store refuses a viewer. */
export async function setPersonGrade(id: number, grade: Grade): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/grade`, { grade }, session.user);
  replace(sheet, p);
  return p;
}

/** Flags the person with `reason` until `until` (blank: the sheet's today); the store refuses
 *  anyone but a steward and a blank reason. */
export async function flagPerson(id: number, reason: string, until: string): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/flag`, { reason, until }, session.user);
  replace(sheet, p);
  return p;
}

/** Sets the person's approver (blank: none); the store refuses a viewer. */
export async function setApprover(id: number, user: string): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/approver`, { user }, session.user);
  replace(sheet, p);
  return p;
}

/** Unretires the person on the sheet's today; the store refuses anyone not retired. */
export async function unretirePerson(id: number): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/unretire`, {}, session.user);
  replace(sheet, p);
  return p;
}

/** Swaps the person with the one above (`up`) or below (`down`) in the list; the store refuses
 *  moving the top person up or the bottom one down. The list takes the order the store answers. */
export async function movePerson(id: number, direction: 'up' | 'down'): Promise<void> {
  const sheet = session.sheet;
  const r = await postJson<{ order: number[] }>(`${base(sheet)}/${id}/move`, { direction }, session.user);
  if (session.sheet !== sheet) return;
  const place = new Map(r.order.map((pid, i) => [pid, i]));
  people.list = [...people.list].sort((a, b) =>
    (place.get(a.id) ?? Number.MAX_SAFE_INTEGER) - (place.get(b.id) ?? Number.MAX_SAFE_INTEGER));
}

/** Adds a hold to the person from `from` (blank: the sheet's today) to `to` (blank: no end). */
export async function holdPerson(id: number, from: string, to: string): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/hold`, { from, to }, session.user);
  replace(sheet, p);
  return p;
}

/** The signed-in user starts watching the person, or stops when they already watch them. */
export async function toggleWatch(id: number): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/watch`, {}, session.user);
  replace(sheet, p);
  return p;
}

/** Gives the person the alias `alias`; a blank one, or one in use as a name or alias, is refused. */
export async function addAlias(id: number, alias: string): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/aliases`, { alias }, session.user);
  replace(sheet, p);
  return p;
}

/** Names `patronId` as a patron of the person. */
export async function addPatron(id: number, patronId: number): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(`${base(sheet)}/${id}/patrons`, { patronId }, session.user);
  replace(sheet, p);
  return p;
}

/** Merges the person into `intoId` (a steward only): the store moves their claims, names, patrons
 *  and pool memberships to the other and removes them. The sheet's people, claims and pools are
 *  re-read so every figure follows. */
export async function mergePerson(id: number, intoId: number): Promise<void> {
  const sheet = session.sheet;
  await postJson<Person>(`${base(sheet)}/${id}/merge`, { intoId }, session.user);
  if (session.sheet === sheet) {
    selectedPeople.delete(id);
    await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadCrews(sheet)]);
  }
}

/** Undoes the last merge into the person (by the steward who made it, on the same sheet-today): the
 *  store puts the merged person back at the end of the list with the claims and aliases that came
 *  from them. The sheet's people, claims and pools are re-read so every figure follows. */
export async function undoMerge(id: number): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`${base(sheet)}/${id}/merge-undo`, {}, session.user);
  if (session.sheet === sheet) {
    await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadCrews(sheet)]);
  }
}

/** Transfers the person to the sheet `toSheet` (a steward only): the store moves them, with their
 *  grades, names and claims, to that sheet and removes them here. The sheet's people, claims and
 *  pools are re-read so every figure follows. */
export async function transferPerson(id: number, toSheet: string): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`${base(sheet)}/${id}/transfer`, { toSheet }, session.user);
  if (session.sheet === sheet) {
    selectedPeople.delete(id);
    await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadCrews(sheet)]);
  }
}

/** Undoes the transfer that brought the person to this sheet (a steward only, on the sheet-today they
 *  arrived): the store transfers them back to the sheet they came from. The sheet's people, claims
 *  and pools are re-read so every figure follows. */
export async function undoTransfer(id: number): Promise<void> {
  const sheet = session.sheet;
  await postJson<unknown>(`${base(sheet)}/${id}/transfer-undo`, {}, session.user);
  if (session.sheet === sheet) {
    selectedPeople.delete(id);
    await Promise.all([loadPeople(sheet), loadClaims(sheet), loadPools(sheet), loadCrews(sheet)]);
  }
}

/** The claims of a person that count in the live totals: SETTLED ones, OPEN or PENDING ones bound by a
 *  statement (whatever their date), and other OPEN or PENDING ones (held or not: a hold only takes a cut out of the pools) while the
 *  person has not reached their retirement date; never a claim still deferred. */
export function liveClaims(person: Person, list: Claim[]): Claim[] {
  return list.filter((c) => !isDeferred(c) && (c.status === 'SETTLED' || ((c.status === 'OPEN' || c.status === 'PENDING') && c.stated)
    || ((c.status === 'OPEN' || c.status === 'PENDING') && !retiredNow(person))));
}

/** The claims whose amount counts in claimed: those that count (see liveClaims) and those a hold
 *  (the claim's own or its person's) leaves out; a hold takes a claim out of the due figures only. */
export function claimedClaims(person: Person, list: Claim[]): Claim[] {
  return list.filter((c) => !isDeferred(c) && (c.status === 'SETTLED' || ((c.status === 'OPEN' || c.status === 'PENDING') && c.stated)
    || ((c.status === 'OPEN' || c.status === 'PENDING') && !retiredNow(person))));
}

/** How many days, up to and including the sheet's today, a claim keeps its person active. */
const ACTIVE_DAYS = 30;

/** Whether the person is active: they have an OPEN or PENDING claim that counts (see liveClaims)
 *  dated within the ACTIVE_DAYS days up to and including the sheet's today. */
export function isActive(person: Person, list: Claim[]): boolean {
  const today = figureDay();
  if (!today) return false;
  const from = new Date(Date.parse(`${today}T00:00:00Z`) - (ACTIVE_DAYS - 1) * 86_400_000).toISOString().slice(0, 10);
  return liveClaims(person, list).some((c) => (c.status === 'OPEN' || c.status === 'PENDING')
    && c.date >= from && c.date <= today);
}

export const people = $state({ sheet: '', list: [] as Person[] });

/** The ids of the people ticked for a bulk action on the active sheet. */
export const selectedPeople = new SvelteSet<number>();

function base(sheet: string): string {
  return `/api/sheets/${encodeURIComponent(sheet)}/people`;
}

/** Re-read the people of `sheet` from the store. A reply for a sheet no longer active is dropped. */
export async function loadPeople(sheet: string): Promise<void> {
  if (people.sheet !== sheet) {
    people.sheet = sheet;
    people.list = [];
    selectedPeople.clear();
  }
  if (!sheet) return;
  const list = await getJson<Person[]>(`${base(sheet)}?user=${encodeURIComponent(session.user)}`);
  if (session.sheet === sheet) people.list = list;
}

export async function addPerson(name: string, grade: Grade, terms = '', contact = '', tags = ''): Promise<Person> {
  const sheet = session.sheet;
  const p = await postJson<Person>(base(sheet), { name, grade, terms, contact, tags }, session.user);
  if (session.sheet === sheet) noteTags(p.tags);
  if (session.sheet === sheet && !people.list.some((x) => x.id === p.id)) people.list.push({ ...p, watched: false });
  return p;
}

/** Thrown when the person was saved by someone else since `version` was loaded; carries the
 *  person as the store holds it now (already put in the list). */
export class StalePersonError extends Error {
  constructor(readonly current: Person) {
    super('The person was saved by someone else in the meantime');
  }
}

/** Puts the store's answer for a person in the list; an answer without `watched` (only the watch
 *  toggle and the list are per user) keeps the one shown. */
function replace(sheet: string, p: Person): void {
  if (session.sheet === sheet) {
    people.list = people.list.map((x) => (x.id === p.id ? { ...p, watched: p.watched ?? x.watched } : x));
  }
}

/** Saves an edit made to `version` of the person, recording `grade` from `gradeFrom` (blank: the
 *  sheet's today; a blank from-date with the grade unchanged records nothing). A stale version
 *  rejects with StalePersonError. `terms` are recorded from `termsFrom`, keeping those recorded
 *  from other dates (blank: from the beginning of time). */
export async function updatePerson(id: number, name: string, grade: Grade, gradeFrom: string, terms: string,
  contact: string, version: number, tags = '', termsFrom = ''): Promise<Person> {
  const sheet = session.sheet;
  let p: Person;
  try {
    p = await postJson<Person>(`${base(sheet)}/${id}`, { name, grade, gradeFrom, terms, termsFrom, contact, tags, version }, session.user);
  } catch (e) {
    const body = e instanceof HttpError ? (e.body as { error?: string; person?: Person } | null) : null;
    if (e instanceof HttpError && e.status === 409 && body?.error === 'stale' && body.person) {
      replace(sheet, body.person);
      throw new StalePersonError(body.person);
    }
    throw e;
  }
  replace(sheet, p);
  if (session.sheet === sheet) noteTags(p.tags);
  return p;
}

/** Takes the person's statement: the store binds their counting claims to the figures they have now,
 *  or — given an as-of date (yyyy-mm-dd, on or before the sheet's today) — to the figures they had at
 *  the end of that date, which becomes the statement's date. */
export async function takeStatement(id: number, asOf = ''): Promise<Person> {
  const sheet = session.sheet;
  const r = await postJson<{ person: Person; claims: Claim[] }>(`${base(sheet)}/${id}/statement`,
    asOf ? { asOf } : {}, session.user);
  if (session.sheet === sheet) {
    replace(sheet, r.person);
    const fresh = new Map(r.claims.map((c) => [c.id, c]));
    claims.list = claims.list.map((c) => fresh.get(c.id) ?? c);
  }
  return r.person;
}

/** Cancels the person's last statement (a steward only): the claims it bound become live again. */
export async function cancelStatement(id: number): Promise<Person> {
  const sheet = session.sheet;
  const r = await postJson<{ person: Person; claims: Claim[] }>(`${base(sheet)}/${id}/unstate`, {}, session.user);
  if (session.sheet === sheet) {
    replace(sheet, r.person);
    const fresh = new Map(r.claims.map((c) => [c.id, c]));
    claims.list = claims.list.map((c) => fresh.get(c.id) ?? c);
  }
  return r.person;
}

/** The quick-add bar: a DRAFT claim of `amount`, dated the sheet's today with an empty note, for the
 *  person named `name` or going by it as an alias (ignoring case and surrounding spaces); the store adds the person first, with
 *  sheet's default grade (A when blank), when the name is not on the sheet. One change: a refusal writes nothing. */
export async function quickAdd(name: string, amount: string): Promise<Claim> {
  const sheet = session.sheet;
  const r = await postJson<{ person: Person; claim: Claim; created: boolean }>(
    `/api/sheets/${encodeURIComponent(sheet)}/quick-add`, { name, amount }, session.user);
  if (session.sheet === sheet) {
    if (!people.list.some((x) => x.id === r.person.id)) people.list.push({ ...r.person, watched: false });
    if (!claims.list.some((x) => x.id === r.claim.id)) claims.list.unshift(r.claim);
  }
  return r.claim;
}

/** The paste box: lines of `name,amount,date,note`, each a claim for the named person, added (or, for a
 *  line matching one of their DRAFTs by date and note, that DRAFT edited) and opened by the signed-in
 *  user, in order. One change: if any line fails the claim form's rules or could not be opened,
 *  nothing is changed. Answers how many lines went through; the sheet's claims are re-read so they
 *  show in the store's order. */
export async function pasteClaims(text: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ added: number }>(
    `/api/sheets/${encodeURIComponent(sheet)}/paste`, { text }, session.user);
  if (session.sheet === sheet) await loadClaims(sheet);
  return r.added;
}

/** The import box: lines of `name,grade,terms,contact` (the last two may be absent or blank), each
 *  in order: a line naming a person on the sheet (by name or alias) updates them as the person form
 *  would, any other line adds a person. One change: if any line fails the form's rules, or repeats a
 *  name or contact of the paste, nothing is imported. Answers how many were added and updated; the
 *  people are re-read so they show in the store's order. */
export async function importPeople(text: string): Promise<{ added: number; updated: number }> {
  const sheet = session.sheet;
  const r = await postJson<{ added: number; updated: number }>(`${base(sheet)}/import`, { text }, session.user);
  if (session.sheet === sheet) await loadPeople(sheet);
  return r;
}

/** Gives the selected people `grade` from `gradeFrom` (blank: the sheet's today) together, each in
 *  list order as the person form would. One change: a refusal writes nothing. Answers how many were
 *  changed; the selection is cleared and the people re-read. */
export async function bulkGrade(ids: number[], grade: Grade, gradeFrom: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ graded: number }>(`${base(sheet)}/grade`, { ids, grade, gradeFrom }, session.user);
  if (session.sheet === sheet) {
    selectedPeople.clear();
    await loadPeople(sheet);
  }
  return r.graded;
}

/** Retires the selected people from `date` (blank: the sheet's today) together, each in list order
 *  as the row's retire would. One change: a refusal writes nothing. Answers how many were retired;
 *  the selection is cleared and the people re-read. */
export async function bulkRetire(ids: number[], date: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ retired: number }>(`${base(sheet)}/retire`, { ids, date }, session.user);
  if (session.sheet === sheet) {
    selectedPeople.clear();
    await loadPeople(sheet);
  }
  return r.retired;
}

/** Holds the selected people from `from` (blank: the sheet's today) to `to` (blank: no end)
 *  together, each in list order as the row's hold would. One change: a refusal writes nothing.
 *  Answers how many were held; the selection is cleared and the people re-read. */
export async function bulkHold(ids: number[], from: string, to: string): Promise<number> {
  const sheet = session.sheet;
  const r = await postJson<{ held: number }>(`${base(sheet)}/hold`, { ids, from, to }, session.user);
  if (session.sheet === sheet) {
    selectedPeople.clear();
    await loadPeople(sheet);
  }
  return r.held;
}
