// The people on the loaded sheet, in the order they were added, each with their claims newest
// first. Replaced whenever a sheet is loaded (re-read from the store) and updated in place by the
// person and claim forms. `rates` is the sheet's rates: per grade, a percent with two decimals
// ("12.50") from a from-date (yyyy-MM-dd), or from the beginning of time when `from` is null. A
// grade may have several; a claim uses the one in force on its date (see `rateOn`).
//
//   import { people } from './people.svelte';
//   people.list    // Person[]
//   people.rates   // Rate[]
//   people.periods // Period[], by from-date
//   people.settings // Settings: the clerk limit, the floor and the roles
//   people.watched  // number[]: the ids of the people the signed-in user watches
//   people.editing  // number[]: the ids of the claims the signed-in user's open editors lock, as
//                   // the store held them when the sheet was loaded (replaced on every load)

import { session } from './session.svelte';

/** A grade code: A, B, C, or one added to the sheet (one to three capital letters). */
export type Grade = string;
/**
 * A claim's status: DRAFT -> OPEN -> SETTLED, and DRAFT or OPEN -> VOID. A clerk settling a claim
 * whose due is above the clerk limit makes it PENDING instead: a steward then approves it (SETTLED)
 * or rejects it (OPEN again); it can be voided too. A PENDING claim is open (see `isOpen`) and is
 * bound by a statement like any other claim that counts: while one binds it, it shows and totals the bound figure. A claim whose due
 * is above the review threshold in force on its date goes to REVIEW when opened: unnumbered and
 * counted in no total until a steward reviews it (OPEN, numbered then); it can be voided too.
 */
export type ClaimStatus = 'DRAFT' | 'OPEN' | 'PENDING' | 'SETTLED' | 'VOID' | 'DELETED' | 'REVIEW';
/**
 * A claim; `amount` is a decimal string with two decimals ("10.00"), `date` is yyyy-MM-dd, and
 * `number` is its number on the sheet, given when opened: the sheet-wide sequence ("3") or, with period numbering on, its period's ("P1-2", "X-1" in no period) (null for a draft, and for a claim voided while a draft; a voided claim keeps its number).
 * `settledDue` is the due fixed when it was settled (two decimals); null unless it was settled
 * while its grade had a rate, and then its due stays live. `openedBy` is the user who opened it
 * (null when never opened); that user cannot settle it. `stated` is whether the person's last
 * statement bound it, to `statedDue` (two decimals; null when it had no figure then): its due as
 * shown then, late charge included. It shows and totals that figure until the next statement,
 * whatever the sheet's today or later rate or grade changes would make it.
 */
export type Claim = {
  id: number;
  personId: number;
  amount: string;
  date: string;
  note: string;
  status: ClaimStatus;
  number: string | null;
  settledDue: string | null;
  openedBy: string | null;
  stated: boolean;
  statedDue: string | null;
  /** For a correction (a negative amount): the number of the SETTLED claim it corrects. */
  /** Its due-by (yyyy-MM-dd), fixed when it was created: the terms-th business day after its
   *  date (skipping weekends and the sheet's holidays), for the first of the person's own terms, their grade's terms, the sheet's terms, as in force on the day it was created (the sheet's today then). */
  dueBy: string;
  corrects: string | null;
  /** Its external reference, unique on the sheet without regard to case; null when none. */
  ref: string | null;
  /** Its tags, trimmed, lower-cased, without repeats, sorted and joined by commas ("a,b"); null when none. */
  tags: string | null;
  /** The date (yyyy-MM-dd) it was last deferred until; null when never deferred. See `deferred`. */
  deferredUntil: string | null;
  /** How many proofs it has; see the sheet's proof threshold. */
  proofs: number;
  /** How many of its proofs are photos; the rest are receipts. See the sheet's proof kinds. */
  photos: number;
  /** For a claim split off another: the original's number; null otherwise. */
  splitFrom: string | null;
  /** The number of the bulk settle batch that settled it (or sent it to PENDING); null when settled one at a time or never settled. */
  batch: number | null;
  /** Whether it was added while its period was soft-closed. */
  lateEntry: boolean;
  /** Its review day (yyyy-MM-dd): the sheet's today when it last went to REVIEW; null when it never did. */
  reviewDay: string | null;
  /** Its pending day (yyyy-MM-dd): the sheet's today when it last went to PENDING; null when it never did. */
  pendingDay: string | null;
  /** The last day (yyyy-MM-dd, a sheet-today) a reminder was written for it; null when never reminded. */
  reminded: string | null;
  /** Whether a steward waived its late charge: it then bears none, whatever its overdue state. */
  waived: boolean;
  /** Whether it is held: an OPEN or PENDING held claim counts in no due figure unless a statement bound it,
   *  exactly as a held person's claims (it stays in claimed). */
  held: boolean;
  /** The user a steward last assigned its review to, or null when never assigned. */
  reviewAssignee: string | null;
  /** Its status log, oldest first: one line per status it has had,
   *  `<STATUS> by <user> on <date> due=<due>` (the sheet's today and its due at that change). */
  log: string[];
  /** Its place in the order claims were added: a forward-only rate applies only to claims added after it was saved. */
  added: number;
};
/**
 * A person; `version` goes up by one on every saved edit (an edit sends the one it loaded).
 * `statementCount` is how many statements were taken of them; `statedTotal` and `statementDate`
 * the due-total (two decimals, or n/a) and date of the last one (null before the first).
 * `retiredFrom` is the date (yyyy-MM-dd) they are retired from, null when not retired: a person
 * with one counts as retired at once, whatever the date, and no claim dated after it can be added.
 * `retirements` is their past retirements, oldest first: each from its from-date to the day they
 * were unretired; no claim dated after the from and before the to of one can be added.
 * `holds` is their holds in from-date order, each from a from-date to an optional to-date (both
 * inclusive); `held` is whether they have any. Their OPEN claims dated within a hold count in no
 * due figure (their own due-total, the sheet's due totals, a period's total) unless a statement
 * bound them, though they stay in claimed and the claimed-total; their other open claims and their SETTLED claims still do.
 * `patrons` is the ids of the other people on the sheet they named as patrons, each at most once.
 * `grades` is their dated grades, the beginning of time first: the first grade they were given has
 * no from-date. A claim uses the grade in force on its date, the list the one on the sheet's today
 * (see `gradeOn`); `grade` is the one the store found in force on its today when it sent them.
 */
/** One holder of a claim's share: another person on the sheet and their percent (two decimals). */
export type Share = { personId: number; share: string };

/** A past retirement: from its from-date to the day the person was unretired (yyyy-MM-dd). */
export type Retirement = { from: string; to: string };

export type Person = {
  id: number;
  name: string;
  grade: Grade | null;
  grades: DatedGrade[];
  version: number;
  statementCount: number;
  statedTotal: string | null;
  statementDate: string | null;
  retiredFrom: string | null;
  retirements: Retirement[];
  /** One per SNAPSHOT written for them, oldest first: "<the day being left> <due-total>". */
  snapshots: string[];
  /** One per statement still standing, oldest first by date: "<statement date> <due-total>". */
  statements: string[];
  holds: Hold[];
  held: boolean;
  claims: Claim[];
  patrons: number[];
  /** Their own terms in days in force on the sheet's today (null: none, the terms of their grade or
   *  the sheet's apply). */
  terms: number | null;
  /** Their own terms from the beginning of time (null: none). */
  baseTerms: number | null;
  /** Their own terms recorded from a from-date (yyyy-MM-dd), by from-date; a claim uses those with
   *  the latest from-date on or before its date, or else `baseTerms`. */
  datedTerms: DatedTerms[];
  /** Their contact, trimmed and lower-cased (null: none). */
  contact: string | null;
  /** Their tags, trimmed, lower-cased, without repeats, sorted and joined by commas ("a,b"); null when none. */
  tags: string | null;
  /** Their aliases, other names they go by, sorted as names are compared. */
  aliases: string[];
  /** Whether their name or an alias is used on another sheet of the sheet's tree. */
  clashing: boolean;
  /** The sheet they were transferred from (null: not transferred here). */
  origin: string | null;
  /** The reason of a steward's flag while it is in force on the sheet's today (null: none in force). */
  flag: string | null;
  /** The user who may approve or reject this person's PENDING claims as a steward may (null: none). */
  approver: string | null;
};
/** A hold on a person from a from-date to a to-date (yyyy-MM-dd, inclusive; null: no end). */
export type Hold = { from: string; to: string | null };

/** A grade a person has from a from-date (yyyy-MM-dd; null: from the beginning of time). */
export type DatedGrade = { grade: Grade; from: string | null };
/** A grade's rate from a from-date (null: from the beginning of time) through a to-date (null: no end). */
/** `version` counts the rate's versions: the newest is the one in force. */
/** `forwardAfter`: for a forward-only rate (saved with a from-date on or after the sheet's today),
 *  it applies only to claims whose `added` is above it; null: it applies to every claim. */
export type Rate = { grade: Grade; from: string | null; pct: string; to: string | null; version: number; forwardAfter: number | null };

/**
 * A period on the sheet: a unique name and inclusive from and to dates (yyyy-MM-dd); none overlap.
 * `closedTotal` is the due-total fixed when it was closed (two decimals; null while open). No claim
 * whose due-by falls inside a closed period can be added, edited or have its status changed.
 */
/**
 * The fiscal year, FY<yyyy>, a date (yyyy-MM-dd) falls in: fiscal years run twelve months from the
 * first day of the sheet's fiscal start month, named by the calendar year that first day falls in.
 */
export function fiscalYear(date: string): string {
  const start = Number(people.settings.fiscalStartMonth) || 1;
  const year = Number(date.slice(0, 4));
  const month = Number(date.slice(5, 7));
  return `FY${month >= start ? year : year - 1}`;
}

export type Period = {
  name: string;
  from: string;
  to: string;
  closed: boolean;
  closedTotal: string | null;
  /** Each person's figure fixed when it was closed (two decimals), by person id; empty while open.
   *  A person with none (added after the close) shows 0.00 for it. */
  personTotals: Record<string, string>;
  /** Whether it is soft-closed: its due-total and people's figures are fixed as for a close, but
   *  claims dated inside it can still be added, edited and have their status changed. */
  softClosed: boolean;
  /** The most OPEN or PENDING claims a person may have in it (claims whose due-by falls in it); null for no cap. */
  cap: number | null;
  /** Each person's carried figure fixed when it was closed or soft-closed (two decimals), by person
   *  id; empty while open. A person with none (added after the close) shows 0.00 for it. */
  personCarried: Record<string, string>;
  /** Each person's opening balances pasted for it, added up (two decimals), by person id: part of
   *  their carried figure while it is open (a close fixes them into `personCarried`). */
  personOpenings: Record<string, string>;
  /** Whether a steward has locked it: a locked period cannot be reopened until unlocked. */
  locked: boolean;
  /** Each pool member's cut fixed when it was closed or soft-closed, as it stood then (two
   *  decimals), by pool name then member key; empty while open. A pool absent showed no cuts then. */
  poolCuts?: Record<string, Record<string, string>>;
  /** The store's id of the period: ids rise in the order periods were added. */
  id: number;
};

/** A user name's role on the sheet; any name without one is a clerk. */
export type Role = { user: string; role: 'clerk' | 'steward' | 'viewer' | 'restricted' };
/** A delegation of the steward role to `user` by the steward `by`, `from` to `to` inclusive (yyyy-MM-dd). */
export type Delegation = { user: string; by: string; from: string; to: string };
/**
 * The sheet's settings: `clerkLimit` (two decimals; null for no limit) is the highest due a clerk
 * may settle (a due of n/a is within any limit; stewards settle anything), `floor` (two decimals)
 * the least a claim's live due can be, `terms` the days a claim is due within, `gradeTerms` each
 * grade's own terms (a grade left out uses `terms`; a claim's due-by is fixed when it is created,
 * from the terms in force on the day it is created, the sheet's today), `gradeGrace` each grade's grace days (a grade
 * left out has none; a claim is overdue only once its due-by plus the grace of its person's grade on
 * its date, as in force then, is past), `latePct` (two decimals) the percent of its figure an overdue claim's due
 * gains for every full 30 days it is overdue, `policyDate` (yyyy-MM-dd, or '' for the sheet's today)
 * the date before which a claim rounds half up (on or after it, half to even), `rounding` the
 * rounding mode in force on the sheet's today ('half-up', 'half-even', or '' for none; dated: a claim
 * with a mode in force on its date rounds by it instead of by the policy date), `periodNumberingFrom`
 * (yyyy-MM-dd, or '' for off) the date from which claims opened are numbered within their period, `entryDate`
 * (yyyy-MM-dd, or '' for off) the default date of a new claim in place of the sheet's today, and `roles` the
 * names given a role, by name. `cap` (two decimals; null for none) is the most a person's due-total
 * can be (see `personDueCents`). Those with a figure are as in force on the sheet's today; `history`
 * holds every dated value recorded, by key ('floor', 'late-pct', 'terms', 'terms-A', 'clerk-limit',
 * 'cap', ...), in from-date order (a null value is none). `policyVersions` holds the from-date of
 * each policy version (a save of the rounding, floor, cap, terms, late percent or clerk limit) in
 * the order made, version 1 first (null: none, it counts always).
 */
export type Dated = { from: string; value: string | null };
/**
 * The actions of the permission matrix. `permissions` holds, for each, the roles that may take it
 * as a comma separated list; '' keeps the standing rule (open, settle, void and close by clerk and
 * steward; reassign and reopen by steward;
 * today by anyone but a viewer). Not dated.
 */
export const PERM_ACTIONS = ['open', 'settle', 'void', 'reassign', 'close', 'reopen', 'today'] as const;
export type PermAction = (typeof PERM_ACTIONS)[number];
export type Settings = { history: Record<string, Dated[]>; clerkLimit: string | null; cap: string | null; pot: string | null; potHistory: Dated[]; alertThreshold: string | null; escalateAfter: string; scoreMid: string; scoreHigh: string; scoreLog: string; reviewSla: string; pendingSla: string; maxOpen: string; defaultGrade: string; proofKinds: string; parent: string; fiscalStartMonth: string; parentRates: Rate[][]; proofThreshold: string | null; gradeProof: Partial<Record<Grade, string>>; gradeLimit: Partial<Record<Grade, string>>; noteThreshold: string | null; reviewThreshold: string | null; floor: string; terms: number; gradeTerms: Partial<Record<Grade, number>>; gradeGrace: Partial<Record<Grade, number>>; latePct: string; policyDate: string; rounding: string; periodNumberingFrom: string; graceDays: string; entryDate: string; roles: Role[]; delegations: Delegation[]; permissions: Partial<Record<PermAction, string>>; policyVersions: (string | null)[]; policyHistory: PolicyVersion[] };

/** A policy version as made: its number, the key it saved, that value's from-date (null: none) and the value (null: none). */
export type PolicyVersion = { version: number; key: string; from: string | null; value: string | null };

/** A reason on the sheet's void list and how many VOID claims were voided with it. */
export type VoidReason = { reason: string; count: number };
/** A sheet note: the sheet's today when it was added, who added it and its text. */
export type Note = { id: number; date: string; user: string; text: string };

/** A claim template: a name, an amount (two decimals) and a note. A claim made from it copies them. */
export type Template = { name: string; amount: string; note: string };

/**
 * A person's plan: an amount (two decimals), a start and an end date (yyyy-MM-dd, the end not
 * before the start) and either every N days (`every`) or a day of the month 1 to 31 (`day`, the other
 * null). Generating makes a DRAFT claim for each plan date (the start, then every `every` days; or
 * that day in every month from the start's month, a day beyond the month's length falling on its
 * last day, dates before the start left out) up to the end and the sheet's today that has none yet;
 * `generated` is how many claims it has made so far. `changes` are its amount changes, oldest first;
 * `amount` is the one in force now, applying to the claims generated from then on.
 */
export type Plan = { id: number; personId: number; amount: string; start: string; every: number | null; day: number | null; end: string; generated: number; sheet: string | null; paused: boolean; pauses: PlanPause[]; changes: PlanChange[] };

/** A plan's amount change: the sheet's today it was made on (yyyy-MM-dd) and the new amount. */
export type PlanChange = { date: string; amount: string };

/**
 * A plan's pause: the sheet's today it was paused on and the one it was resumed on (null while still
 * paused). A plan date on or after `paused` and before `resumed` is skipped.
 */
export type PlanPause = { paused: string; resumed: string | null };

/** Whether the plan date (yyyy-MM-dd) falls in one of the plan's pauses, and so is skipped. */
function planSkipped(pl: Plan, date: string): boolean {
  return (pl.pauses ?? []).some((p) => date >= p.paused && (p.resumed == null || date < p.resumed));
}

/**
 * The plan's first `count` dates after `today` and on or before its end, in order: the start then
 * every N days, or the day of the month in every month from the start's month (a day beyond the
 * month's length falling on its last day, dates before the start left out), dates in a pause left
 * out. A plan paused and not resumed has none. Dates are yyyy-MM-dd.
 */
export function planNextDates(pl: Plan, today: string, count = 5): string[] {
  const out: string[] = [];
  if (pl.paused) return out;
  const iso = (d: Date) => d.toISOString().slice(0, 10);
  const start = new Date(pl.start + 'T00:00:00Z');
  if (pl.day == null) {
    const every = pl.every ?? 0;
    if (every < 1) return out;
    for (let d = start; iso(d) <= pl.end && out.length < count; d = new Date(d.getTime() + every * 86_400_000)) {
      if (iso(d) > today && !planSkipped(pl, iso(d))) out.push(iso(d));
    }
    return out;
  }
  for (let y = start.getUTCFullYear(), m = start.getUTCMonth(); out.length < count; m++) {
    if (m === 12) { m = 0; y++; }
    if (iso(new Date(Date.UTC(y, m, 1))) > pl.end) break;
    const length = new Date(Date.UTC(y, m + 1, 0)).getUTCDate();
    const d = iso(new Date(Date.UTC(y, m, Math.min(pl.day, length))));
    if (d >= pl.start && d <= pl.end && d > today && !planSkipped(pl, d)) out.push(d);
  }
  return out;
}

/**
 * A pool member: a person of the sheet (personId, pool null) or another pool of the sheet (pool, its
 * name; personId null), the share percent (two decimals), and the membership's from- and to-date
 * (yyyy-MM-dd, inclusive; null when open).
 */
export type PoolMember = {
  personId: number | null;
  pool: string | null;
  name: string;
  share: string;
  from: string | null;
  to: string | null;
  /** The sheet's today it was added on (yyyy-MM-dd). */
  addedOn?: string;
};
/** A pool: a unique name and its members, in the order added. `crew` marks a crew's pool (see
 *  `crewPool`): its members are the crew's, not added to it as a pool's are. `addedOn` is the
 *  sheet's today it was added on (yyyy-MM-dd). */
export type Pool = { name: string; addedOn?: string; members: PoolMember[]; crew?: boolean };

/** A crew: its name, its lead (id and name), the sheet's today it was added on, and its members
 *  (each a person of the sheet, with the sheet's today they were added on), in the order added. */
export type Crew = { name: string; leadId: number | null; lead: string; addedOn?: string; members: { personId: number; name: string; addedOn?: string }[] };

/** Figures added up over a sheet's descendants: its people count, due-total and overdue-total. */
/** `withSelf`: the sheet's own live figures are already added in (a screen showing the sheet as of a
 *  date: the consolidated figures are not dated). */
/** `dues`, `overdues`, `names`: one entry per person of those sheets: their due-total (n/a left
 *  out), their overdue-total, and their name and aliases as names are compared. */
/** `gradeDueTotals`: per grade, the due-totals of the people on it (retired left out) added up;
 *  `statusCounts`: per status, the count of claims in it (absent ones are 0). */
export type Descendants = { people: number; dueTotal: string; overdueTotal: string; gradeDueTotals?: Record<string, string>; statusCounts?: Record<string, number>; withSelf?: boolean;
  /** How many claims are overdue and count live, over every sheet sent. */
  overdueCount?: number;
  dues?: string[]; overdues?: string[]; names?: string[][];
  /** One entry per person of those sheets: their settled-total, open-total and cut total. */
  settleds?: string[]; opens?: string[]; cuts?: string[] };

export const people = $state({
  list: [] as Person[],
  rates: [] as Rate[],
  /** The sheet's grades: A, B and C, then those added to it, in the order they were added. */
  grades: ['A', 'B', 'C'] as Grade[],
  /** The sheet's retired grades: not to be chosen for a new person or in an edit. */
  retiredGrades: [] as Grade[],
  /** The sheet's holidays (yyyy-mm-dd, earliest first): skipped, with weekends, when a due-by is counted. */
  holidays: [] as string[],
  /** Every tag ever used on the sheet, sorted; each shows a due-total (see `tagDueCents`). */
  tags: [] as string[],
  /** The sheet's void reasons, in the order added, each with the count of VOID claims voided with it. */
  voidReasons: [] as VoidReason[],
  /** The sheet's notes, newest first (as of the date shown: those added by then). */
  notes: [] as Note[],
  /** The sheet's claim templates, in the order first saved. */
  templates: [] as Template[],
  /** The sheet's plans, in the order added. */
  plans: [] as Plan[],
  /** The sheet's pools, in the order added. */
  pools: [] as Pool[],
  /** The sheet's crews, in the order added. */
  crews: [] as Crew[],
  /** Each claim's comment lines by claim id, oldest first: `<user> on <date>: <text>`. */
  comments: {} as Record<number, string[]>,
  /** Each claim's lines by claim id, oldest first: `<label> <qty> x <unit>`. */
  lines: {} as Record<number, string[]>,
  /** Each shared claim's holders by claim id, in the order they were given (see `sharedOutCents`). */
  shares: {} as Record<number, Share[]>,
  periods: [] as Period[],
  watched: [] as number[],
  /** The signed-in user's role on the sheet as loaded (as of the date shown, when one is). */
  role: 'clerk' as string,
  editing: [] as number[],
  /** The people this screen added since the sheet was last loaded: a restricted user sees them until the next load. */
  addedHere: [] as number[],
  /** The number of the sheet's last bulk settle batch; null when there has been none. */
  lastBatch: null as number | null,
  /** Every descendant sheet's figures (as each shows them) added up, the sheet itself left out. */
  descendants: { people: 0, dueTotal: '0.00', overdueTotal: '0.00' } as Descendants,
  settings: { history: {}, clerkLimit: null, cap: null, pot: null, potHistory: [], alertThreshold: null, escalateAfter: '', scoreMid: '', scoreHigh: '', scoreLog: '', reviewSla: '', pendingSla: '', maxOpen: '', defaultGrade: '', proofKinds: '', parent: '', fiscalStartMonth: '1', parentRates: [], proofThreshold: null, gradeProof: {}, gradeLimit: {}, noteThreshold: null, reviewThreshold: null, floor: '1.00', terms: 14, gradeTerms: {}, gradeGrace: {}, latePct: '0.00', policyDate: '', rounding: '', periodNumberingFrom: '', graceDays: '', entryDate: '', roles: [], delegations: [], permissions: {}, policyVersions: [], policyHistory: [] } as Settings,
});

/** The keys the people list can be sorted by on this screen. */
export type SortKey = 'added' | 'name' | 'grade' | 'due-total';

/**
 * How this screen shows the list: `showRetired` lists retired people too, and `sortBy` the key the
 * rows are shown in (`added` is list order). Off and `added` when the screen is first opened;
 * loading a sheet leaves them as they are. Sorting only changes what this screen shows.
 */
export const view = $state({ showRetired: false, sortBy: 'added' as SortKey });

/**
 * The people in the order this screen shows them under `key`: by name as names are compared, by
 * grade on the sheet's today (none last), or by due-total ascending with n/a last. Equal keys keep
 * list order (the sort is stable). The list itself is not reordered.
 */
export function sortedPeople(list: Person[], key: SortKey): Person[] {
  if (key === 'added') return list;
  const keyed = list.map((p, i) => ({ p, i, k: sortKeyOf(p, key) }));
  keyed.sort((a, b) => {
    if (a.k !== b.k) {
      if (a.k === null) return 1;
      if (b.k === null) return -1;
      return a.k < b.k ? -1 : 1;
    }
    return a.i - b.i;
  });
  return keyed.map((x) => x.p);
}

function sortKeyOf(p: Person, key: SortKey): string | number | null {
  switch (key) {
    case 'name': return nameKey(p.name);
    case 'grade': return gradeOn(p, session.today) ?? null;
    case 'due-total': return personDueCents(p);
    default: return null;
  }
}

/**
 * The claims and the people selected for a bulk action, by id. Cleared when a sheet is loaded and
 * once a bulk action on them has run.
 */
export const selection = $state({ claims: [] as number[], people: [] as number[] });

/** Whether a person is retired: they are as soon as they have a retirement date, whatever it is. */
export function retired(p: Person): boolean {
  return p.retiredFrom != null;
}

/** A pool member's key, unique in its pool: the person's id, or `pool-<name>` for a pool. */
export function memberKey(m: PoolMember): string {
  return m.pool != null ? `pool-${m.pool}` : String(m.personId);
}

/** Whether a pool member is a retired person (one with a retirement date); a pool never is. */
function memberRetired(m: PoolMember): boolean {
  if (m.personId == null) return false;
  const p = people.list.find((x) => x.id === m.personId);
  return p !== undefined && retired(p);
}

function shareCents(text: string): number {
  return Math.round(Number(text) * 100);
}

/** Whether a pool member is a person with a hold in force on the sheet's today (or on `today`); a pool never is. */
function memberHeld(m: PoolMember, today = session.today): boolean {
  if (m.personId == null) return false;
  const p = people.list.find((x) => x.id === m.personId);
  return p !== undefined && p.holds.some((h) => h.from <= today && (h.to === null || today <= h.to));
}

/** Whether a pool membership's dates include the sheet's today; one that does not is left out of
 *  the pool entirely (not in its total share, nor its balance, and no cut). */
export function memberInDates(m: PoolMember, today = session.today): boolean {
  return (m.from == null || m.from <= today) && (m.to == null || today <= m.to);
}

/** The total of a pool's shares in cents, a retired member's share counted as given, a member out
 *  of its dates left out. */
export function poolTotalCents(pool: Pool, today = session.today): number {
  return pool.members.reduce((sum, m) => sum + (!memberInDates(m, today) ? 0 : shareCents(m.share)), 0);
}

/**
 * A crew as a pool under its name: the lead, then the members in the order added, at equal shares of
 * 100.00 split as patrons' shares are (each rounded half to even), the remainder on the lead (on the
 * first member when the crew has no lead).
 */
export function crewPool(crew: Crew): Pool {
  const ids = [...(crew.leadId === null ? [] : [{ personId: crew.leadId, name: crew.lead }]), ...crew.members];
  const each = ids.length === 0 ? 0 : divHalfEven(10000, ids.length);
  const shares = ids.map(() => each);
  if (ids.length > 0) shares[0] += 10000 - each * ids.length;
  return {
    name: crew.name,
    addedOn: crew.addedOn,
    crew: true,
    members: ids.map((m, i) => ({
      personId: m.personId,
      pool: null,
      name: m.name,
      share: (shares[i] / 100).toFixed(2),
      from: null,
      to: null,
    })),
  };
}

/** Every pool of the sheet: its pools in the order added, then its crews' pools in the order added. */
export function allPools(): Pool[] {
  return [...people.pools, ...people.crews.map(crewPool)];
}

/** The pool a pool is a member of, if any (among `pools`, the sheet's pools by default). */
export function parentPool(name: string, pools: Pool[] = people.pools): Pool | undefined {
  return pools.find((p) => p.members.some((m) => m.pool === name));
}

/**
 * The pools, the pot and the day a cut is worked out on: by default the sheet's pools and pot as
 * they are now, on the sheet's today (see `cutsAsOf` for an earlier day).
 */
export type CutBasis = { day: string; pools: Pool[]; pot: string | null };

function currentBasis(): CutBasis {
  return { day: session.today, pools: people.pools, pot: people.settings.pot };
}

/** The pot as it stood at the end of `day`: the latest saved on or before it, null when none. */
function potAsOf(day: string): string | null {
  let pot: string | null = null;
  for (const d of people.settings.potHistory ?? []) {
    if (d.from <= day) pot = d.value;
  }
  return pot;
}

/** Whether something added on `addedOn` (none: from the start) had been added by the end of `day`. */
function addedBy(addedOn: string | undefined, day: string): boolean {
  return addedOn == null || addedOn <= day;
}

/**
 * Each member's cut of the named pool (or crew) as it stood at the end of `day`, with that day as
 * the sheet's today: the pools, crews and members added by then, the pot as it stood then, the
 * holds in force that day. Null when the pool did not exist then or showed no cuts (see poolCuts).
 */
export function cutsAsOf(name: string, day: string): Map<string, bigint> | null {
  const pools = people.pools
    .filter((p) => addedBy(p.addedOn, day))
    .map((p) => ({ ...p, members: p.members.filter((m) => addedBy(m.addedOn, day)) }));
  const crews = people.crews
    .filter((c) => addedBy(c.addedOn, day))
    .map((c) => crewPool({ ...c, members: c.members.filter((m) => addedBy(m.addedOn, day)) }));
  const pool = [...pools, ...crews].find((p) => p.name === name);
  if (pool === undefined) return null;
  return poolCuts(pool, 0, { day, pools, pot: potAsOf(day) });
}

/**
 * Each member's cut of the named pool (or crew) for a period: while it is closed or soft-closed, the
 * cuts fixed then (null when the pool showed none then); otherwise as they stood at its to-date.
 */
export function periodCuts(name: string, period: Period): Map<string, bigint> | null {
  if (period.closed || period.softClosed) {
    const fixed = period.poolCuts?.[name];
    if (fixed === undefined) return null;
    return new Map(Object.entries(fixed).map(([k, v]) => [k, BigInt(shareCents(v))]));
  }
  return cutsAsOf(name, period.to);
}

/** A non-negative whole number divided by a positive one, rounded half to even. */
function bigDivHalfEven(n: bigint, d: bigint): bigint {
  const q = n / d;
  const r = n % d;
  if (r * 2n > d || (r * 2n === d && q % 2n === 1n)) return q + 1n;
  return q;
}

/**
 * A pool's pot in cents: the sheet's pot for a pool that is a member of none, else its cut in the
 * pool above. Null when there is none (no sheet pot, or the pool above has no cuts).
 */
export function poolPotCents(pool: Pool, depth = 0, basis: CutBasis = currentBasis()): bigint | null {
  const above = depth < 10 ? parentPool(pool.name, basis.pools) : undefined;
  if (above === undefined) {
    const potText = basis.pot;
    return potText == null || potText === '' ? null : BigInt(shareCents(potText));
  }
  return poolCuts(above, depth + 1, basis)?.get(`pool-${pool.name}`) ?? null;
}

/**
 * Each member's cut of the pool's pot in cents, by member key: the pot times their share over the
 * shares of the members with a cut, rounded half to even; a retired member's is 0, and so is that of
 * a person with a hold in force on the sheet's today (their share is spread over the others in
 * proportion to those members' shares). The remainder goes to the member with the smallest non-zero
 * cut, the latest added on a tie (a member whose cut is 0 gets none); when no cut is non-zero it
 * goes to the last member with a cut and a share; when no member has a cut, each shows 0. A member out of its
 * dates has no cut at all. Null when the pool is unbalanced, has no pot, or every member in its
 * dates is retired.
 */
export function poolCuts(pool: Pool, depth = 0, basis: CutBasis = currentBasis()): Map<string, bigint> | null {
  const day = basis.day;
  const inDay = (m: PoolMember) => memberInDates(m, day);
  if (poolTotalCents(pool, day) !== 10000) return null;
  const potCents = poolPotCents(pool, depth, basis);
  if (potCents === null) return null;
  const inDates = pool.members.filter(inDay);
  if (inDates.length > 0 && inDates.every(memberRetired)) return null;
  const out = new Map<string, bigint>();
  const withCut = (m: PoolMember) => inDay(m) && !memberRetired(m) && !memberHeld(m, day);
  const cutShares = BigInt(pool.members.reduce((t, m) => t + (withCut(m) ? shareCents(m.share) : 0), 0));
  let sum = 0n;
  let top: { key: string; cut: bigint } | null = null;
  let lastShared: string | null = null;
  for (const m of pool.members) {
    if (!inDay(m)) continue; // left out entirely: no cut
    const key = memberKey(m);
    if (!withCut(m) || cutShares <= 0n) {
      out.set(key, 0n);
      continue;
    }
    const s = shareCents(m.share);
    const cut = bigDivHalfEven(potCents * BigInt(s), cutShares);
    out.set(key, cut);
    sum += cut;
    if (s > 0) lastShared = key;
    if (cut > 0n && (top === null || cut <= top.cut)) top = { key, cut };
  }
  const to = top?.key ?? lastShared;
  if (to !== null) out.set(to, (out.get(to) ?? 0n) + potCents - sum);
  return out;
}

/**
 * A person's cut total in cents: their cut in every pool they are a member of, added up; a pool
 * that shows no cuts (unbalanced, or no pot) adds nothing.
 */
export function personCutCents(person: Person): number {
  const key = String(person.id);
  let sum = 0n;
  for (const pool of allPools()) {
    if (!pool.members.some((m) => m.pool == null && m.personId === person.id)) continue;
    sum += poolCuts(pool)?.get(key) ?? 0n;
  }
  return Number(sum);
}

/** The sheet's cut total in cents: everyone's cut total, added up, trimmed. */
export function sheetCutCents(): number {
  return trimmedSum(people.list.map(personCutCents));
}

/** The period whose dates contain `date` (yyyy-MM-dd), or undefined when none does. */
export function periodOf(date: string): Period | undefined {
  return people.periods.find((p) => p.from <= date && date <= p.to);
}

/**
 * A person's due-total for a period, in cents: while it is closed or soft-closed, the figure fixed
 * for them then (0 for a person added later); otherwise the dues (as shown now) of their claims
 * whose due-by falls in it that counted at the end of its last day (`countsAsOf`).
 */
export function personPeriodDueCents(p: Person, period: Period): number {
  if (period.closed || period.softClosed) {
    const fixed = period.personTotals?.[String(p.id)];
    return fixed == null ? 0 : cents(fixed);
  }
  let sum = 0;
  for (const c of p.claims) {
    if (countsAsOf(c, p, period.to) && period.from <= c.dueBy && c.dueBy <= period.to) sum += dueCents(c, p) ?? 0;
  }
  return sum;
}

/**
 * A person's carried figure for a period, in cents: while it is closed or soft-closed, the figure
 * fixed for them then (0 for a person added later); otherwise the dues (as shown now) of their
 * claims that count at the end of its last day (`countsAsOf`) whose due-by falls in a period ending
 * before it starts, and that were still OPEN or PENDING then (by the status log), plus the opening
 * balances pasted for them for it.
 */
export function personPeriodCarriedCents(p: Person, period: Period): number {
  if (period.closed || period.softClosed) {
    const fixed = period.personCarried?.[String(p.id)];
    return fixed == null ? 0 : cents(fixed);
  }
  const opening = period.personOpenings?.[String(p.id)];
  let sum = opening == null ? 0 : cents(opening);
  for (const c of p.claims) {
    const from = periodOf(c.dueBy);
    if (from === undefined || from.to >= period.from) continue;
    const status = statusAsOf(c, period.to);
    if (status !== 'OPEN' && status !== 'PENDING') continue;
    if (countsAsOf(c, p, period.to)) sum += dueCents(c, p) ?? 0;
  }
  return sum;
}

/** A period's due-total, in cents: the people's figures for it (`personPeriodDueCents`) added up. */
export function periodDueCents(period: Period): number {
  return people.list.reduce((sum, p) => sum + personPeriodDueCents(p, period), 0);
}

/**
 * A period's classic due-total, in cents: while it is closed or soft-closed, the figures fixed then
 * (as `personPeriodDueCents`); otherwise the dues (as shown now) of the claims whose due-by falls in
 * it that count by their status now (`countsLive`), across the sheet.
 */
export function classicPeriodDueCents(period: Period): number {
  if (period.closed || period.softClosed) {
    return people.list.reduce((sum, p) => sum + personPeriodDueCents(p, period), 0);
  }
  let sum = 0;
  for (const p of people.list) {
    for (const c of p.claims) {
      if (countsLive(c, p) && period.from <= c.dueBy && c.dueBy <= period.to) sum += dueCents(c, p) ?? 0;
    }
  }
  return sum;
}

/**
 * How many claims belong to a period (their due-by falls inside its dates), across the sheet,
 * VOID and DELETED claims left out.
 */
export function periodClaimsCount(period: Period): number {
  let n = 0;
  for (const p of people.list) {
    for (const c of p.claims) {
      if (c.status !== 'VOID' && c.status !== 'DELETED' && period.from <= c.dueBy && c.dueBy <= period.to) n++;
    }
  }
  return n;
}

/** The sheet's classic due-total in cents: every person's due-total added up, n/a skipped, not trimmed. */
export function classicDueCents(): number {
  return people.list.reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0);
}

/**
 * The person's grade in force on `date` (yyyy-MM-dd): the one whose from-date is the latest on or
 * before it, the first grade applying from the beginning of time; undefined when none applies.
 */
export function gradeOn(p: Person, date: string): Grade | undefined {
  let best: DatedGrade | undefined;
  for (const g of p.grades) {
    if (g.from !== null && g.from > date) continue;
    if (best === undefined || (best.from ?? '') < (g.from ?? '')) best = g;
  }
  return best?.grade;
}

/**
 * How the screen shows a person's name: "<name> (<grade in force on the sheet's today>)", or the
 * plain name when no grade is in force. Exports, audit lines, imports and selects use the plain name.
 */
export function shownName(p: Person): string {
  const g = gradeOn(p, session.today);
  return g === undefined ? p.name : `${p.name} (${g})`;
}

/**
 * The grade's percent in force on `date` (yyyy-MM-dd): the rate whose from-date is the latest one
 * on or before it, a rate with no from-date applying from the beginning of time; undefined when none
 * applies, or when that rate's to-date is before `date`. A grade with no rate in force on the
 * sheet uses its parent sheet's, then the parent's parent, up to three levels up, then (for a cloned
 * sheet) the rates of the sheet it was cloned from, looked for the same way. Given `added` (a
 * claim's), forward-only rates saved after that claim was added are left out: the rate that applies
 * to the claim; without it, the rate in force.
 */
export function rateOn(grade: Grade | undefined, date: string, added?: number): string | undefined {
  if (grade === undefined) return undefined;
  // The sheet's own rate, else those it falls back on: its parents, then the sheet it was cloned from.
  for (const rates of [people.rates, ...(people.settings.parentRates ?? [])]) {
    const applying = added === undefined ? rates : rates.filter((r) => r.forwardAfter == null || r.forwardAfter < added);
    const pct = rateIn(applying, grade, date);
    if (pct !== undefined) return pct;
  }
  return undefined;
}

/** The grade's percent in force on `date` among one sheet's `rates`; undefined when none. */
function rateIn(rates: Rate[], grade: Grade, date: string): string | undefined {
  let best: Rate | undefined;
  for (const r of rates) {
    if (r.grade !== grade || (r.from !== null && r.from > date)) continue;
    if (best === undefined || (best.from ?? '') < (r.from ?? '')) best = r;
  }
  if (best?.to != null && best.to < date) return undefined;
  return best?.pct;
}

/** An amount as typed: a number with up to two decimals, 0.00 or more. */
export const AMOUNT = /^\d+(\.\d{1,2})?$/;
/** A claim's amount: as `AMOUNT`, or negative for a correction. */
export const SIGNED_AMOUNT = /^-?\d+(\.\d{1,2})?$/;

/** Whether a claim is a correction: a negative amount, due with no floor and no late charge. */
export function isCorrection(c: Claim): boolean {
  return c.amount.trim().startsWith('-');
}

/** A two-decimal amount string in whole cents, so sums are exact. */
export function cents(amount: string): number {
  const text = amount.trim();
  const negative = text.startsWith('-');
  const [whole, frac = ''] = (negative ? text.slice(1) : text).split('.');
  const c = Number(whole) * 100 + Number((frac + '00').slice(0, 2));
  return negative ? -c : c;
}

/** Whole cents shown with two decimals ("13.50", "-0.30"). */
export function money(c: number): string {
  const abs = Math.abs(c);
  return `${c < 0 ? '-' : ''}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`;
}

/** Whether a claim is open: OPEN, or PENDING a steward's approval. */
export function isOpen(c: Claim): boolean {
  return c.status === 'OPEN' || c.status === 'PENDING';
}

/** Whether a claim is deferred now: open (or settled), with a deferred-until date after the sheet's
 *  today, and not bound by a statement (a bound claim's deferral takes effect only once the binding
 *  ends, even if it was settled meanwhile). Until then it counts in no total, is not overdue and
 *  cannot be settled. */
export function deferred(c: Claim): boolean {
  return (isOpen(c) || c.status === 'SETTLED') && !c.stated && c.deferredUntil != null && session.today < c.deferredUntil;
}

/** Whether a claim counts toward claimed and the totals: only open and SETTLED ones do. */
export function counts(c: Claim): boolean {
  return isOpen(c) || c.status === 'SETTLED';
}

/** Whether a claim is left out of the live totals as held: once the sheet's today reaches the person's
 *  retirement date, every claim of theirs is. A hold (the person's or the claim's own) leaves nothing out
 *  of any total; it only takes the person's cut from the pools (see `memberHeld`). */
export function withinHold(c: Claim, p: Person): boolean {
  return p.retiredFrom != null && p.retiredFrom <= session.today;
}

/** Whether a person's claim counts in the live totals: as `counts`, but not an open one dated
 *  within one of their holds, unless a statement bound it, nor a deferred one. */
export function countsLive(c: Claim, p: Person): boolean {
  return (c.status === 'SETTLED' && !deferred(c)) || (isOpen(c) && !deferred(c) && (c.stated || !withinHold(c, p)));
}

/** A claim's status at the end of `end` (yyyy-MM-dd), by its status log (whose dates are the
 *  sheet's today at each change); undefined when it had none yet (added after). */
export function statusAsOf(c: Claim, end: string): ClaimStatus | undefined {
  let status: ClaimStatus | undefined;
  for (const line of c.log) {
    const m = /^(\S+) by .* on (\d{4}-\d{2}-\d{2}) due=/.exec(line);
    if (m && m[2] <= end) status = m[1] as ClaimStatus;
  }
  return status;
}

/** Whether a person's claim counts in a period ending on `end`: by its status then (`statusAsOf`),
 *  left out when deferred or held as `countsLive` says. */
export function countsAsOf(c: Claim, p: Person, end: string): boolean {
  const status = statusAsOf(c, end);
  if (status === undefined) return false;
  const open = status === 'OPEN' || status === 'PENDING';
  // A hold leaves out only a claim that is open now: one voided since counts by its status then.
  return status === 'SETTLED' || (open && !deferred(c) && (c.stated || !isOpen(c) || !withinHold(c, p)));
}

/** How many days, up to and including the sheet's today, a claim's date may be in to make its person active. */
export const ACTIVE_DAYS = 30;

/**
 * Whether a person is active: they have an open (OPEN or PENDING) claim that counts live
 * (`countsLive`) dated within the `ACTIVE_DAYS` days up to and including the sheet's today.
 */
export function active(p: Person): boolean {
  const since = addDays(session.today, -(ACTIVE_DAYS - 1));
  return p.claims.some((c) => isOpen(c) && countsLive(c, p) && since <= c.date && c.date <= session.today);
}

/** Whether a person's claim counts in claimed: as `countsLive`, but a hold (the person's or the
 *  claim's own) does not leave it out — only the due figures leave the totals while held. A reached
 *  retirement still leaves out a claim no statement bound. */
export function countsClaimed(c: Claim, p: Person): boolean {
  const retiredNow = p.retiredFrom != null && p.retiredFrom <= session.today;
  return (c.status === 'SETTLED' && !deferred(c)) || (isOpen(c) && !deferred(c) && (c.stated || !retiredNow));
}

/** The sum of a person's claims that count in claimed (`countsClaimed`), in cents,
 *  leaving out claims that correct another. */
export function claimedCents(p: Person): number {
  return p.claims.reduce((sum, c) => sum + (countsClaimed(c, p) && c.corrects == null ? cents(c.amount) : 0), 0);
}

/**
 * `amountCents` times a two-decimal percent, divided by 100, in cents rounded half up (away from
 * zero) when `halfUp`, otherwise half to even.
 */
function applyRate(amountCents: number, pct: string, halfUp: boolean): number {
  const product = amountCents * cents(pct);
  const whole = Math.floor(product / 10000);
  const rest = product - whole * 10000;
  if (rest > 5000) return whole + 1;
  if (rest === 5000) {
    if (halfUp) return product > 0 ? whole + 1 : whole;
    return whole % 2 !== 0 ? whole + 1 : whole;
  }
  return whole;
}

/**
 * Whether a claim's live figures round half up: by the sheet's rounding mode in force on its date
 * (a correction's, the date of the claim it corrects) when one is; with none, when that date is
 * before the sheet's policy date (blank: the sheet's today); otherwise half to even.
 */
function roundsHalfUp(c: Claim): boolean {
  let date = c.date;
  if (c.corrects != null) {
    for (const p of people.list) {
      const target = p.claims.find((x) => x.number === c.corrects);
      if (target) {
        date = target.date;
        break;
      }
    }
  }
  const mode = settingOn('rounding', date, null);
  if (mode === 'half-up') return true;
  if (mode === 'half-even') return false;
  return date < (people.settings.policyDate || session.today);
}

/**
 * A dated setting's value in force on a date: the one recorded with the latest from-date on or
 * before it; `start` (the sheet's starting value, or null for none) before every from-date.
 */
function settingOn(key: string, date: string, start: string | null): string | null {
  let value = start;
  for (const d of people.settings.history?.[key] ?? []) {
    if (d.from <= date) value = d.value;
  }
  return value;
}

/** Whether a claim's due was fixed when it was settled. */
function frozen(c: Claim): boolean {
  return c.status === 'SETTLED' && c.settledDue != null;
}

/**
 * A claim's due, in cents: the figure fixed when it was settled, otherwise the due its last
 * statement bound it to (as shown then, late charge included), otherwise its amount times the rate in force on the claim's date of the
 * person's grade in force on that date, raised to the sheet's floor in force on that date, plus the late charge on that floored figure; null when it has no figure (n/a).
 */
export function dueCents(c: Claim, p: Person): number | null {
  if (frozen(c)) return cents(c.settledDue!);
  // A statement binds the due as shown, late charge and floor included: while bound, the claim
  // shows that figure, whatever the sheet's today, rates or settings become.
  if (c.stated) return c.statedDue == null ? null : cents(c.statedDue);
  const figure = figureCents(c, gradeOn(p, c.date));
  if (figure === null) return null;
  // The floor is applied to the rate figure first (a correction has none); the late charge is
  // worked out on the floored figure.
  const floored = isCorrection(c) ? figure : Math.max(figure, cents(settingOn('floor', c.date, '1.00') ?? '1.00'));
  return floored + lateCents(c, floored);
}

/** A live claim's figure before any late charge and floor: its amount times its rate. */
function figureCents(c: Claim, grade: Grade | undefined): number | null {
  const pct = rateOn(grade, c.date, c.added);
  return pct === undefined ? null : applyRate(cents(c.amount), pct, roundsHalfUp(c));
}

/** Whole days from one yyyy-MM-dd date to another. */
function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86400000);
}

/** A yyyy-MM-dd date plus whole days. */
function addDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * 86400000).toISOString().slice(0, 10);
}

/**
 * An overdue claim's late charge on its figure, in cents: for every full 30 days past its due-by,
 * the sheet's late percent in force on that boundary date (due-by plus 30, 60, 90 ... days) of the
 * figure plus the charges of the boundaries before it (compounding), rounded like a due, the charges added up (a boundary at 0.00 adds nothing); 0 when it is
 * not overdue. It follows the sheet's today until the claim is settled, or while a statement binds
 * the claim (its due as shown then, this charge included, is bound).
 */
function lateCents(c: Claim, figure: number): number {
  // A waived claim bears no late charge from then on, whatever its overdue state.
  if (!overdue(c) || isCorrection(c) || c.waived) return 0;
  const start = graceEnd(c);
  const periods = Math.floor(daysBetween(start, session.today) / 30);
  let charge = 0;
  for (let k = 1; k <= periods; k++) {
    const pct = settingOn('late-pct', addDays(start, 30 * k), '0.00') ?? '0.00';
    if (cents(pct) !== 0) charge += applyRate(figure + charge, pct, roundsHalfUp(c));
  }
  return charge;
}

/**
 * The sum of a person's figures, in cents: the dues of their counted claims (those with a figure).
 * Null (n/a) when their grade on the sheet's today has no rate then, unless a counted claim has a
 * figure (fixed when settled or bound by a statement, or from the grade and rate in force on its
 * own date).
 */
function figuresCents(p: Person): number | null {
  const counted = p.claims.filter((c) => countsLive(c, p));
  const dues = counted.map((c) => ownDueCents(c, p));
  const parts = heldParts(p, () => true);
  if (rateOn(gradeOn(p, session.today), session.today) === undefined && dues.every((d) => d === null)
    && parts.length === 0) return null;
  return dues.reduce<number>((sum, d) => sum + (d ?? 0), 0) + parts.reduce((sum, d) => sum + d, 0);
}

/**
 * A holder's part of a claim (whose due is `due` cents), in cents: a settled claim's parts stay
 * frozen, its fixed due times the share divided by 100, rounded half to even; otherwise the claim's
 * amount times the share divided by 100, times the rate of the holder's own grade in force on the
 * claim's date divided by 100, rounded as the claim rounds. Null when the holder's grade has no rate
 * then (a part of 0.00 that gives the holder no figure).
 */
function partCents(c: Claim, due: number, s: Share): number | null {
  if (frozen(c)) return applyRate(due, s.share, false);
  const holder = people.list.find((x) => x.id === s.personId);
  const pct = holder === undefined ? undefined : rateOn(gradeOn(holder, c.date), c.date, c.added);
  if (pct === undefined) return null;
  // amount (cents) × share (hundredths) × rate (hundredths) / 10^8, in exact integers.
  const product = BigInt(cents(c.amount)) * BigInt(cents(s.share)) * BigInt(cents(pct));
  const unit = 100000000n;
  const negative = product < 0n;
  const abs = negative ? -product : product;
  let whole = abs / unit;
  const rest = abs - whole * unit;
  if (rest * 2n > unit || (rest * 2n === unit && (roundsHalfUp(c) || whole % 2n !== 0n))) whole += 1n;
  return Number(negative ? -whole : whole);
}

/** The parts of a claim its holders hold, in cents, added up (0 when it has no figure or no holders). */
export function sharedOutCents(c: Claim, p: Person): number {
  const shares = people.shares[c.id];
  if (!shares || shares.length === 0) return 0;
  const due = dueCents(c, p);
  if (due === null) return 0;
  return shares.reduce((sum, s) => sum + (partCents(c, due, s) ?? 0), 0);
}

/** A claim's due as its own person counts it, in cents: its due less its holders' parts; null for n/a. */
function ownDueCents(c: Claim, p: Person): number | null {
  const due = dueCents(c, p);
  return due === null ? null : due - sharedOutCents(c, p);
}

/** The parts, in cents, a person holds of others' claims that count live and pass `which`. */
function heldParts(p: Person, which: (c: Claim) => boolean): number[] {
  const out: number[] = [];
  for (const q of people.list) {
    if (q.id === p.id) continue;
    for (const c of q.claims) {
      const share = people.shares[c.id]?.find((s) => s.personId === p.id);
      if (!share || !countsLive(c, q) || !which(c)) continue;
      const due = dueCents(c, q);
      const part = due === null ? null : partCents(c, due, share);
      if (part !== null) out.push(part);
    }
  }
  return out;
}

/** A claim's holders as shown on it: `<name> <share>`, comma and space separated. */
export function sharesShown(c: Claim): string {
  return (people.shares[c.id] ?? [])
    .map((s) => `${people.list.find((x) => x.id === s.personId)?.name ?? ''} ${s.share}`)
    .join(', ');
}

/**
 * A person's due-total, in cents: the sum of their figures, at most the cap (in force on the date of
 * their latest claim that counts) less their cut
 * total (the cap covers both; not below 0). Null (n/a) as `figuresCents`; a due-total of n/a is not
 * capped. Everything that adds up due-totals uses it.
 */
export function personDueCents(p: Person): number | null {
  const sum = figuresCents(p);
  const cap = settingOn('cap', capDate(p), null);
  if (sum === null || cap == null) return sum;
  return Math.min(sum, Math.max(0, cents(cap) - personCutCents(p)));
}

/**
 * A person's settled-total, in cents: the dues of their SETTLED claims that count, at their frozen
 * figures (corrections included). Not capped. With `openTotalCents` it adds up to the sum of their
 * figures before the cap.
 */
export function settledTotalCents(p: Person): number {
  return p.claims
    .filter((c) => c.status === 'SETTLED' && countsLive(c, p))
    .reduce((sum, c) => sum + (ownDueCents(c, p) ?? 0), 0)
    + heldParts(p, (c) => c.status === 'SETTLED').reduce((sum, d) => sum + d, 0);
}

/**
 * A person's open-total, in cents: the dues of their open (OPEN or PENDING) claims that count live
 * (a held, deferred or retired-and-excluded one is left out, as from the due-total). Not capped.
 */
export function openTotalCents(p: Person): number {
  return p.claims
    .filter((c) => isOpen(c) && countsLive(c, p))
    .reduce((sum, c) => sum + (ownDueCents(c, p) ?? 0), 0)
    + heldParts(p, isOpen).reduce((sum, d) => sum + d, 0);
}

/** The date a person's cap is taken on: that of their latest claim that counts, else the sheet's today. */
function capDate(p: Person): string {
  return p.claims.filter((c) => countsLive(c, p)).reduce<string | null>((d, c) => (d === null || c.date > d ? c.date : d), null)
    ?? session.today;
}

/** The sheet's current policy version: the number of versions made (0 for none). */
export function policyVersion(): number {
  return people.settings.policyVersions.length;
}

/** The policy version in force on `date`: the number of versions whose from-date is on or before it (or that have none). */
export function policyVersionOn(date: string): number {
  return people.settings.policyVersions.filter((from) => from === null || from <= date).length;
}

/** How many of the sheet's claims have `version` as their policy version (that in force on their date). */
export function policyClaimCount(version: number): number {
  let n = 0;
  for (const p of people.list) for (const c of p.claims) if (policyVersionOn(c.date) === version) n++;
  return n;
}

/** The due, in cents, of the sheet's claims that count (`counts`) and have `version` as their policy version, added up (n/a skipped). */
export function policyDueCents(version: number): number {
  let sum = 0;
  for (const p of people.list) {
    for (const c of p.claims) if (counts(c) && policyVersionOn(c.date) === version) sum += dueCents(c, p) ?? 0;
  }
  return sum;
}

/** A person's excess, in cents: how far the sum of their figures is above the cap less their cut total; 0 otherwise. */
export function excessCents(p: Person): number {
  const sum = figuresCents(p);
  const capped = personDueCents(p);
  return sum === null || capped === null ? 0 : sum - capped;
}

/** A crew's due-total, in cents: its lead's and members' due-totals added up, n/a skipped. */
export function crewDueCents(crew: Crew): number {
  const ids = [...(crew.leadId === null ? [] : [crew.leadId]), ...crew.members.map((m) => m.personId)];
  return ids.reduce((sum, id) => {
    const p = people.list.find((x) => x.id === id);
    const d = p ? personDueCents(p) : null;
    return sum + (d ?? 0);
  }, 0);
}

/** The due-totals of the people the signed-in user watches, added up, in cents (0 for no one). */
export function watchedDueCents(): number {
  return people.watched.reduce((sum, id) => {
    const p = people.list.find((x) => x.id === id);
    const d = p ? personDueCents(p) : null;
    return sum + (d ?? 0);
  }, 0);
}

/** Cents shown with two decimals, or n/a when there is no value. */
export function moneyOrNa(c: number | null): string {
  return c === null ? 'n/a' : money(c);
}

/** A claim's due-by (yyyy-MM-dd), fixed by the server when the claim was created. */
export function dueBy(c: Claim): string {
  return c.dueBy;
}

/**
 * The grace days a claim gets: those of its person's grade in force on the claim's date, as in
 * force on that date (the 'grace-<grade>' setting); 0 when that grade has none then.
 */
function graceDaysOf(c: Claim): number {
  const p = people.list.find((q) => q.id === c.personId);
  const grade = p === undefined ? undefined : gradeOn(p, c.date);
  if (grade === undefined) return 0;
  const days = settingOn(`grace-${grade}`, c.date, null);
  return days == null || days === '' ? 0 : Number(days);
}

/** The date a claim's overdue days are counted from: its due-by plus its grace days (see `graceDaysOf`). */
function graceEnd(c: Claim): string {
  const days = graceDaysOf(c);
  return days === 0 ? dueBy(c) : addDays(dueBy(c), days);
}

/** Whether a claim is late for review: REVIEW, with its review day plus the sheet's review SLA
 *  (none when blank) before the sheet's today. */
export function reviewLate(c: Claim): boolean {
  const sla = people.settings.reviewSla;
  if (c.status !== 'REVIEW' || c.reviewDay == null || sla == null || sla === '') return false;
  return addDays(c.reviewDay, Number(sla)) < session.today;
}

/** Whether a claim is late while pending: PENDING, with its pending day plus the sheet's pending SLA
 *  (none when blank) before the sheet's today. */
export function pendingLate(c: Claim): boolean {
  const sla = people.settings.pendingSla;
  if (c.status !== 'PENDING' || c.pendingDay == null || sla == null || sla === '') return false;
  return addDays(c.pendingDay, Number(sla)) < session.today;
}

/** How many claims on the sheet are late while pending, retired people's included. */
export function pendingLateCount(): number {
  return people.list.reduce((n, p) => n + p.claims.filter(pendingLate).length, 0);
}

/** How many claims on the sheet are late for review, retired people's included. */
export function reviewLateCount(): number {
  return people.list.reduce((n, p) => n + p.claims.filter(reviewLate).length, 0);
}

/** Whether a claim is overdue: open (OPEN or PENDING), with its due-by plus its grace days before the sheet's today. */
export function overdue(c: Claim): boolean {
  return isOpen(c) && !deferred(c) && graceEnd(c) < session.today;
}

/** A person's overdue claims that count live. */
export function overdueClaims(p: Person): Claim[] {
  return p.claims.filter((c) => overdue(c) && countsLive(c, p));
}

/** The sum of the dues of a person's counted overdue claims (those with a figure), in cents. */
export function overdueCents(p: Person): number {
  return overdueClaims(p).reduce((sum, c) => sum + (dueCents(c, p) ?? 0), 0);
}

/**
 * The dues of a person's SETTLED claims that count and correct nothing, in cents: the settled
 * figures their score is made of (a correction is left out).
 */
function scoreSettledCents(p: Person): number {
  return p.claims
    .filter((c) => c.status === 'SETTLED' && c.corrects == null && countsLive(c, p))
    .reduce((sum, c) => sum + (dueCents(c, p) ?? 0), 0);
}

/**
 * A person's score: the dues of their SETTLED claims that correct nothing (`scoreSettledCents`)
 * divided by 100, minus 5 for every
 * overdue claim of theirs that counts (`overdueClaims`), rounded half to even to a whole number.
 */
export function personScore(p: Person): number {
  // Worked in hundredths of a cent so the division by 100 stays exact.
  const scaled = scoreSettledCents(p) - 50000 * overdueClaims(p).length; // score times 10000
  const q = Math.floor(scaled / 10000);
  const r = scaled - q * 10000;
  const n = r > 5000 || (r === 5000 && q % 2 !== 0) ? q + 1 : q;
  return n === 0 ? 0 : n;
}

/**
 * A person's score band while both score thresholds are set: HIGH at or above the high one, MID
 * at or above the mid one, else LOW; '' while either is blank.
 */
export function personBand(p: Person): '' | 'HIGH' | 'MID' | 'LOW' {
  const mid = people.settings.scoreMid ?? '';
  const high = people.settings.scoreHigh ?? '';
  if (mid === '' || high === '') return '';
  const score = personScore(p);
  if (score >= Number(high)) return 'HIGH';
  if (score >= Number(mid)) return 'MID';
  return 'LOW';
}

/** The age buckets a person's open dues are split into, by the claim's age in days on the sheet's today. */
export type AgedCents = { d0to30: number; d31to60: number; d61: number };

/**
 * The dues of a person's open (OPEN or PENDING) claims that count live, in cents (those with a
 * figure), split by the claim's age on the sheet's today (the days from its date): 0 to 30, 31 to
 * 60, and 61 or more. A claim dated after today is aged 0 to 30. Not capped.
 */
export function agedCents(p: Person): AgedCents {
  const aged: AgedCents = { d0to30: 0, d31to60: 0, d61: 0 };
  for (const c of p.claims) {
    if (!isOpen(c) || !countsLive(c, p)) continue;
    const due = dueCents(c, p) ?? 0;
    const age = daysBetween(c.date, session.today);
    if (age <= 30) aged.d0to30 += due;
    else if (age <= 60) aged.d31to60 += due;
    else aged.d61 += due;
  }
  return aged;
}

/** `n` divided by `d` (both whole, `d` > 0), rounded half to even to a whole number. */
function divHalfEven(n: number, d: number): number {
  const whole = Math.floor(n / d);
  const twice = 2 * (n - whole * d);
  if (twice > d) return whole + 1;
  if (twice === d) return whole % 2 !== 0 ? whole + 1 : whole;
  return whole;
}

/** A patron of a person with their share of 100.00, in hundredths (cents). */
export interface PatronShare {
  patron: Person;
  share: number;
}

/**
 * A person's patrons with their shares, in the order they were named: 100.00 split equally among
 * them, each share rounded half to even to two decimals, the remainder (100.00 minus the shares
 * added up) given to the first-named patron.
 */
export function patronShares(p: Person): PatronShare[] {
  const named = p.patrons
    .map((id) => people.list.find((x) => x.id === id))
    .filter((x): x is Person => x !== undefined);
  if (named.length === 0) return [];
  const each = divHalfEven(10000, named.length);
  const shares = named.map((patron) => ({ patron, share: each }));
  shares[0].share += 10000 - each * named.length;
  return shares;
}

/** A person's patrons on the sheet with their shares, sorted by name. */
export function patronsOf(p: Person): PatronShare[] {
  return patronShares(p).sort((a, b) =>
    a.patron.name < b.patron.name ? -1 : a.patron.name > b.patron.name ? 1 : 0);
}

/** How many days, up to and including the sheet's today, a settled claim's date may be in to count towards backing. */
export const BACKING_DAYS = 90;

/** A patron's figure towards backing, in cents: their SETTLED claims dated within the `BACKING_DAYS`
 *  days up to and including the sheet's today, each at its frozen (settled) figure, added up. */
function patronFigureCents(x: Person): number {
  const since = addDays(session.today, -(BACKING_DAYS - 1));
  return x.claims
    .filter((c) => c.status === 'SETTLED' && since <= c.date && c.date <= session.today)
    .reduce((s, c) => s + (dueCents(c, x) ?? 0), 0);
}

/** A person's backing, in cents: the sum over their patrons of the patron's figure
 *  (`patronFigureCents`) times their share divided by 100, rounded half to even (0 with none). */
export function backingCents(p: Person): number {
  const product = patronShares(p).reduce((sum, { patron, share }) => sum + patronFigureCents(patron) * share, 0);
  return product < 0 ? -divHalfEven(-product, 10000) : divHalfEven(product, 10000);
}

/** A claim's or person's tags as the screen shows them: sorted, comma and space separated ('' when none). */
export function showTags(c: { tags: string | null }): string {
  return c.tags ? c.tags.split(',').join(', ') : '';
}

/** Adds a saved claim's or person's tags to the sheet's tags ever used, as the store records them. */
export function useTags(c: { tags: string | null }): void {
  if (!c.tags) return;
  people.tags = [...new Set([...people.tags, ...c.tags.split(',')])].sort();
}

/** A tag's due-total, in cents: the dues of the claims that count live (`countsLive`) carrying it,
 *  themselves or through their person (once either way), across the sheet (a claim with two tags
 *  counts in both). Neither capped nor trimmed. */
export function tagDueCents(tag: string): number {
  let sum = 0;
  for (const p of people.list) {
    const personHas = !!p.tags && p.tags.split(',').includes(tag);
    for (const c of p.claims) {
      const has = personHas || (!!c.tags && c.tags.split(',').includes(tag));
      if (has && countsLive(c, p)) sum += dueCents(c, p) ?? 0;
    }
  }
  return sum;
}

/** Every calendar month (yyyy-mm) any claim on the sheet is dated in, in order. */
export function claimMonths(): string[] {
  const months = new Set<string>();
  for (const p of people.list) for (const c of p.claims) months.add(c.date.slice(0, 7));
  return [...months].sort();
}

/** A month's due-total, in cents: the dues of the claims dated in it (yyyy-mm) that count live
 *  (`countsLive`), across the sheet. Neither capped nor trimmed, as `tagDueCents`. */
export function monthDueCents(month: string): number {
  let sum = 0;
  for (const p of people.list) {
    for (const c of p.claims) {
      if (c.date.slice(0, 7) === month && countsLive(c, p)) sum += dueCents(c, p) ?? 0;
    }
  }
  return sum;
}

/** Every claim status, in the order the screen lists them. */
export const STATUSES: readonly ClaimStatus[] = ['DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'REVIEW'];

/** The number of claims on the sheet in a status, retired people's included. */
export function statusCount(s: ClaimStatus): number {
  return people.list.reduce((n, p) => n + p.claims.filter((c) => c.status === s).length, 0);
}

/** How many of the person's claims are in the status. */
export function personStatusCount(p: Person, s: ClaimStatus): number {
  return p.claims.filter((c) => c.status === s).length;
}

/** How many REVIEW claims on the sheet are assigned to `user`. */
export function reviewsAssignedTo(user: string): number {
  return people.list.reduce(
    (n, p) => n + p.claims.filter((c) => c.status === 'REVIEW' && c.reviewAssignee === user).length, 0);
}

/** How many claims on the sheet are overdue and count live, retired people's included. */
export function overdueCount(): number {
  return people.list.reduce((n, p) => n + overdueClaims(p).length, 0);
}

/** The sheet's due-total in cents: every person's due-total added up, n/a skipped, trimmed. */
export function sheetDueCents(): number {
  return trimmedSum(people.list.map(personDueCents).filter((c): c is number => c !== null && c !== undefined));
}

/** The sheet's settled-total in cents: every person's settled-total added up, trimmed. */
export function sheetSettledCents(): number {
  return trimmedSum(people.list.map(settledTotalCents));
}

/** The sheet's open-total in cents: every person's open-total added up, trimmed. */
export function sheetOpenCents(): number {
  return trimmedSum(people.list.map(openTotalCents));
}

/** The sheet's age buckets in cents: every person's age buckets added up (not trimmed). */
export function sheetAgedCents(): AgedCents {
  const total: AgedCents = { d0to30: 0, d31to60: 0, d61: 0 };
  for (const p of people.list) {
    const a = agedCents(p);
    total.d0to30 += a.d0to30;
    total.d31to60 += a.d31to60;
    total.d61 += a.d61;
  }
  return total;
}

/** The sheet's overdue-total in cents: every person's overdue claims' dues added up, trimmed. */
export function sheetOverdueCents(): number {
  return trimmedSum(people.list.map(overdueCents));
}

/** A sheet total of per-person figures: with three or more, the single highest and lowest are left out. */
export function trimmedSum(figures: number[]): number {
  const sum = figures.reduce((a, b) => a + b, 0);
  if (figures.length < 3) return sum;
  return sum - Math.max(...figures) - Math.min(...figures);
}

/** How many distinct people the lists of name keys make: people whose names or aliases match are one. */
export function distinctPeople(names: string[][]): number {
  const root = new Map<string, string>();
  const find = (k: string): string => {
    let r = k;
    while (root.get(r) !== r) r = root.get(r)!;
    root.set(k, r);
    return r;
  };
  let count = 0;
  for (const keys of names) {
    const ks = keys.filter((k) => k !== '');
    const roots = new Set<string>();
    for (const k of ks) if (root.has(k)) roots.add(find(k));
    // A person matching no one yet is a new one; matching several joins them into one.
    count += 1 - roots.size;
    const [first, ...rest] = ks;
    if (first === undefined) continue;
    if (!root.has(first)) root.set(first, first);
    const target = find(first);
    for (const k of rest) {
      if (!root.has(k)) root.set(k, target);
      else root.set(find(k), target);
    }
    for (const r of roots) root.set(r, target);
  }
  return count;
}

/** A name as names are compared: surrounding spaces removed, lower-cased. */
export function nameKey(name: string): string {
  return name.trim().toLowerCase();
}

/** The person on the sheet whose name or an alias equals {@code name} as names are compared, if any. */
export function personNamed(name: string): Person | undefined {
  const key = nameKey(name);
  if (key === '') return undefined;
  return people.list.find((p) => nameKey(p.name) === key || p.aliases.some((a) => nameKey(a) === key));
}

/** A grade's summary due-total, in cents: the due-totals (n/a skipped) of the people not retired
 *  whose grade on `date` (the sheet's today) is that grade. */
export function gradeDueCents(g: Grade, date: string): number {
  return people.list
    .filter((p) => !retired(p) && gradeOn(p, date) === g)
    .reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0);
}
