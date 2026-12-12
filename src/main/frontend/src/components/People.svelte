<script lang="ts">
  import { fig } from '../locale.svelte';
  import { onMount, tick } from 'svelte';
  import { HttpError } from '../api/http';
  import { boundByStatement, bulkOpenClaims, bulkVoidClaims, bulkReassignClaims, bulkRedateClaims, pasteClaims, bulkSettleClaims, countByStatus, counts, formatCents, isDeferred, isOpen, isCorrection, listClaims, listTags, toCents, type Claim } from '../api/claims';
  import PersonClaims from './PersonClaims.svelte';
  import PersonPlans from './PersonPlans.svelte';
  import { generatePlans, listPlans, type Plan } from '../api/plans';
  import { listComments } from '../api/comments';
  import Rates from './Rates.svelte';
  import Periods from './Periods.svelte';
  import Holidays from './Holidays.svelte';
  import VoidReasons from './VoidReasons.svelte';
  import { listVoidReasons, type VoidReason } from '../api/voidReasons';
  import Templates from './Templates.svelte';
  import Pools from './Pools.svelte';
  import { listPools, type Pool } from '../api/pools';
  import Crews from './Crews.svelte';
  import type { Crew } from '../api/crews';
  import { listTemplates, type Template } from '../api/templates';
  import Summary from './Summary.svelte';
  import Header from './Header.svelte';
  import Dashboard from './Dashboard.svelte';
  import { listPeriods, pasteOpenings, periodOn, rolloverYear, undoRollover, type Period } from '../api/periods';
  import { applyRate, listInheritedRates, listRates, rateIn, type Rate, type RateWithdrawn } from '../api/rates';
  import { session } from '../session.svelte';
  import { shows } from '../columns.svelte';
  import { loadMyRole, settingOn, type RoleName } from '../api/settings';
  import { downloadCsv, toCsv } from '../csv';
  import { listPolicyVersions, listTreePeople } from '../api/sheets';
  import { addPatron, listPatrons, type Patron } from '../api/patrons';
  import { listWatches, setWatch } from '../api/watches';
  import { StaleEditError, addAlias, addPerson, bulkGradePeople, bulkHoldPeople, bulkRetirePeople, gradeOn, nameWithGrade, holdPerson, importPeople, listPeople, mergePerson, undoMerge, movePerson, transferPerson, undoTransfer, quickAdd, retirePerson, unretirePerson, flagPerson, setPersonApprover, takeStatement, cancelStatement, updatePerson, type Grade, type Person, type PeopleSortKey } from '../api/people';

  // Every plan on the sheet, in the order added.
  let plans = $state<Plan[]>([]);

  const plansByPerson = $derived.by(() => {
    const by = new Map<number, Plan[]>();
    for (const plan of plans) {
      const list = by.get(plan.personId);
      if (list) list.push(plan);
      else by.set(plan.personId, [plan]);
    }
    return by;
  });

  // The last generate's count of claims made; null while none is shown (and while one runs).
  let planGenerated = $state<number | null>(null);
  let planGenerateError = $state('');
  let generating = $state(false);

  async function generate(): Promise<void> {
    if (generating) return; // a second press before the first has answered
    planGenerated = null;
    planGenerateError = '';
    generating = true;
    try {
      const done = await generatePlans(sheetId);
      for (const claim of done.claims) claimSaved(claim);
      plans = done.plans;
      planGenerated = done.made;
    } catch (e) {
      planGenerateError =
        e instanceof HttpError && e.status === 403
          ? 'This sheet cannot be changed by you now.'
          : 'Could not generate the plans\' claims.';
    } finally {
      generating = false;
    }
  }

  /** Re-read the sheet's plans (after people were merged or moved away). */
  async function reloadPlans(): Promise<void> {
    try {
      plans = await listPlans(sheetId);
    } catch {
      // The plans shown stay as they were; re-loading the sheet reads them again.
    }
  }

  // The people on one loaded sheet. The parent re-mounts this for every sheet load, so the list is
  // re-read from the store each time.
  let {
    sheetId,
    showRetired,
    sortKey = 'added',
    onready,
  }: {
    sheetId: string;
    showRetired: boolean;
    /** How this user's screen orders the people listed: added (list order), name, grade or due-total. */
    sortKey?: PeopleSortKey;
    /** The sheet's people, claims and the rest have been read (or failed to be) and are shown. */
    onready?: (sheetId: string) => void;
  } = $props();

  let people = $state<Person[]>([]);
  let listError = $state('');
  // Every claim on the sheet, newest first.
  let claims = $state<Claim[]>([]);

  const claimsByPerson = $derived.by(() => {
    const by = new Map<number, Claim[]>();
    for (const claim of claims) {
      const list = by.get(claim.personId);
      if (list) list.push(claim);
      else by.set(claim.personId, [claim]);
    }
    return by;
  });

  /**
   * A person's timeline: one line per dated thing about them, by date; on one date their grade
   * changes, then their claims (by amount), then holds, then retirements, then unretirements.
   */
  function timelineOf(person: Person): string[] {
    const items: { date: string; kind: number; amount: number; id: number; text: string }[] = [];
    for (const g of person.grades) {
      if (g.from !== null) items.push({ date: g.from, kind: 0, amount: 0, id: 0, text: `grade ${g.grade}` });
    }
    for (const c of claimsByPerson.get(person.id) ?? []) {
      items.push({ date: c.date, kind: 1, amount: toCents(c.amount), id: c.id, text: `claim ${c.amount} ${c.status}` });
    }
    for (const h of person.holds) {
      items.push({ date: h.from, kind: 2, amount: 0, id: 0, text: h.to === null ? 'hold' : `hold to ${h.to}` });
    }
    for (const r of person.retirements) {
      items.push({ date: r.from, kind: 3, amount: 0, id: 0, text: 'retired' });
      items.push({ date: r.to, kind: 4, amount: 0, id: 0, text: 'unretired' });
    }
    if (person.retiredFrom !== null) {
      items.push({ date: person.retiredFrom, kind: 3, amount: 0, id: 0, text: 'retired' });
    }
    return items
      .map((item, i) => ({ ...item, i }))
      .sort((a, b) => a.date.localeCompare(b.date) || a.kind - b.kind || (a.text < b.text ? -1 : a.text > b.text ? 1 : 0) || a.i - b.i)
      .map((item) => `${item.date} ${item.text}`);
  }

  // The retirement date of each person who has one, by id.
  const retiredFromById = $derived(new Map(people.map((p) => [p.id, p.retiredFrom])));

  /**
   * Whether an open claim (OPEN or PENDING, not bound by a statement) is left out of the live totals,
   * its person's retirement date has been reached (the sheet's today on or after it). A hold (the
   * person's or the claim's own) no longer leaves a claim out of any total.
   */
  function heldOut(claim: Claim): boolean {
    const retiredFrom = retiredFromById.get(claim.personId) ?? null;
    return retiredFrom !== null && retiredFrom <= session.today;
  }

  /**
   * Whether the claim counts in the live totals: a deferred claim does not; otherwise OPEN, PENDING
   * and SETTLED claims do, except that
   * an OPEN or PENDING claim dated within one of its person's holds, or of a person whose retirement
   * date has been reached, does not, unless a statement binds it (then it counts whatever its date).
   */
  function countsLive(claim: Claim): boolean {
    if (!counts(claim) || isDeferred(claim, session.today)) return false;
    if (!isOpen(claim) || boundByStatement(claim)) return true;
    return !heldOut(claim);
  }

  /**
   * Whether the person is active: they have an OPEN or PENDING claim that counts, dated within the
   * 30 days up to and including the sheet's today.
   */
  function isActive(person: Person): boolean {
    return (claimsByPerson.get(person.id) ?? []).some((c) => {
      if (!isOpen(c) || !countsLive(c)) return false;
      const age = daysBetween(c.date, session.today);
      return age >= 0 && age < 30;
    });
  }

  /** Whether an open claim's person has reached their retirement date (the sheet's today on or after it). */
  function retiredOut(claim: Claim): boolean {
    const retiredFrom = retiredFromById.get(claim.personId) ?? null;
    return retiredFrom !== null && retiredFrom <= session.today;
  }

  /**
   * Whether a claim adds to claimed: it does not correct another claim and it counts as it does in the
   * live totals, except that a hold (the person's or the claim's own) does not take it out of claimed;
   * only the due figures leave the totals while held.
   */
  function countsClaimed(c: Claim): boolean {
    if (c.corrects || !counts(c) || isDeferred(c, session.today)) return false;
    if (!isOpen(c) || boundByStatement(c)) return true;
    return !retiredOut(c);
  }

  /** A person's claimed: the sum of their counting claims' amounts, leaving out corrections, in cents. */
  function claimedCents(personId: number): number {
    return (claimsByPerson.get(personId) ?? []).reduce((sum, c) => sum + (countsClaimed(c) ? toCents(c.amount) : 0), 0);
  }

  const claimedTotal = $derived(claims.reduce((sum, c) => sum + (countsClaimed(c) ? toCents(c.amount) : 0), 0));

  // The sheet's rates, each for a grade from a from-date (or from the beginning of time).
  let rates = $state<Rate[]>([]);
  // The rates of the sheet's ancestors, then of the sheet it was cloned from and its chain, nearest
  // first: a grade with no rate of the sheet's own in force on a date takes the nearest one's. Re-read when the sheet's parent is changed.
  let inherited = $state<Rate[][]>([]);
  const rateLevels = $derived([rates, ...inherited]);
  let parentRead = session.parent;
  $effect(() => {
    const parent = session.parent;
    if (parent === parentRead) return;
    parentRead = parent;
    listInheritedRates(sheetId).then(
      (levels) => {
        if (session.parent === parent) inherited = levels;
      },
      () => (listError = 'Could not load the rates of the parent sheet.'),
    );
  });

  function rateSaved(saved: Rate): void {
    const i = rates.findIndex((r) => r.grade === saved.grade && r.from === saved.from);
    if (i >= 0) rates[i] = saved;
    else rates.push(saved);
  }

  function rateWithdrawn(withdrawn: RateWithdrawn): void {
    const i = rates.findIndex((r) => r.grade === withdrawn.grade && r.from === withdrawn.from);
    if (i < 0) return;
    if (withdrawn.rate) rates[i] = withdrawn.rate;
    else rates.splice(i, 1);
  }

  /** The policy date in force: the one set, else the sheet's today. */
  const policyDate = $derived(session.policyDate || session.today);

  /**
   * Whether the claim's live figures round half up: by the sheet's rounding mode in force on its
   * date (or, for a correction, that of the claim it corrects) when one is; with none, when that
   * date is before the policy date. Otherwise they round half to even.
   */
  function roundsHalfUp(claim: Claim): boolean {
    let date = claim.date;
    if (isCorrection(claim.amount) && claim.corrects !== null) {
      const corrected = (claimsByPerson.get(claim.personId) ?? []).find((c) => c.number === claim.corrects);
      if (corrected) date = corrected.date;
    }
    const mode = settingOn(session.dated, 'rounding', date);
    if (mode === 'half-up') return true;
    if (mode === 'half-even') return false;
    return date < policyDate;
  }

  /**
   * `cents` at the rate for `grade` in force on `date`, in cents: the rate figure, before any late
   * charge or floor; null when no rate applies. Only the rates that apply to the claim `claimId`
   * are looked at (a forward-only rate applies only to claims added after it was saved).
   */
  function dueCents(cents: number, grade: Grade, date: string, halfUp: boolean, claimId: number): number | null {
    const rate = rateIn(rateLevels, grade, date, claimId);
    if (rate === undefined) return null;
    return applyRate(cents, toCents(rate.pct), halfUp);
  }

  function formatDue(cents: number | null): string {
    return cents === null ? 'n/a' : formatCents(cents);
  }

  /**
   * A claim's figure: the due fixed when it was settled, when it has one; otherwise the due its
   * person's last statement bound it to (late charge included), when it is bound; otherwise its amount at its person's
   * grade in force on the claim's date's rate in force on that date (null when none applies).
   */
  function claimFigureCents(claim: Claim, person: Person): number | null {
    if (claim.status === 'SETTLED' && claim.settledDue !== null) return toCents(claim.settledDue);
    if (boundByStatement(claim)) return claim.statedDue === null ? null : toCents(claim.statedDue);
    return dueCents(toCents(claim.amount), gradeOn(person, claim.date), claim.date, roundsHalfUp(claim), claim.id);
  }

  /** Whole days from `from` to `to` (both YYYY-MM-DD). */
  function daysBetween(from: string, to: string): number {
    return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
  }

  /** The date `days` days after `date` (both YYYY-MM-DD). */
  function addDays(date: string, days: number): string {
    return new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
  }

  /**
   * The late charge on a claim with this figure: when it is overdue, for every full 30 days past its
   * due-by plus any grace, the late percent in force on that boundary date (that plus 30, 60, 90 ... days) of
   * the figure plus the charges of the boundaries before it (compounding), each rounded like a due, the charges added up. It
   * follows the sheet's today until a statement binds the claim: then it is in the bound due, as a
   * settled claim's charge is in its settled due.
   */
  function lateCents(claim: Claim, figure: number): number {
    if (!overdue(claim) || isCorrection(claim.amount)) return 0; // a correction has no late charge
    const from = overdueFrom(claim);
    const periods = Math.floor(daysBetween(from, session.today) / 30);
    let total = 0;
    for (let n = 1; n <= periods; n++) {
      const pct = toCents(settingOn(session.dated, 'late-pct', addDays(from, 30 * n)) ?? '0.00');
      // compounding: of the figure plus the charges of the boundaries before it
      if (pct !== 0) total += applyRate(figure + total, pct, roundsHalfUp(claim));
    }
    return total;
  }

  /**
   * A claim's due (null when n/a): a settled claim's frozen due; a stated claim's bound due (late
   * charge included, as shown when the statement was taken); a correction's figure alone (no
   * floor, no charge); otherwise its floored figure (the greater of the floor in force on its date
   * and its rate figure) plus the late charge worked out on that floored figure.
   */
  function claimDueCents(claim: Claim, person: Person): number | null {
    const figure = claimFigureCents(claim, person);
    if (figure === null) return null;
    if (claim.status === 'SETTLED' && claim.settledDue !== null) return figure;
    if (boundByStatement(claim)) return figure;
    if (isCorrection(claim.amount)) return figure;
    const floor = toCents(settingOn(session.dated, 'floor', claim.date) ?? '1.00');
    // the floor first, then the late charge worked out on the floored figure
    const floored = Math.max(floor, figure);
    return floored + lateCents(claim, floored);
  }

  /**
   * A holder's part of an unsettled shared claim, in cents: the claim's amount times their share
   * divided by 100, times the rate of the holder's own grade in force on the claim's date divided by
   * 100, rounded like the claim; null when their grade has no rate (a part of 0.00).
   */
  function holderPartCents(claim: Claim, holder: Person, share: string): number | null {
    const rate = rateIn(rateLevels, gradeOn(holder, claim.date), claim.date, claim.id);
    if (rate === undefined) return null;
    // the rounding is symmetric about zero: round the magnitude, then restore the sign
    const cents = toCents(claim.amount);
    const product = BigInt(Math.abs(cents)) * BigInt(toCents(share)) * BigInt(toCents(rate.pct));
    let part = product / 100000000n;
    const remainder = product % 100000000n;
    if (remainder > 50000000n || (remainder === 50000000n && (roundsHalfUp(claim) || part % 2n === 1n))) part += 1n;
    return cents < 0 ? -Number(part) : Number(part);
  }

  /**
   * The parts of the shared claims that count: each holder's part of an unsettled claim is worked
   * at their own grade's rate (see holderPartCents); of a settled one, its frozen due times their
   * share divided by 100, rounded half to even. `given` is, by claim id, what the claim's own person
   * gives up of its due; `taken` is, by holder id, what they take of SETTLED claims and of OPEN and
   * PENDING ones, in cents.
   */
  const shareParts = $derived.by(() => {
    const given = new Map<number, number>();
    const taken = new Map<number, { settled: number; open: number }>();
    for (const claim of claims) {
      if (!claim.shares?.length || !countsLive(claim)) continue;
      const person = personById.get(claim.personId);
      if (person === undefined) continue;
      const due = claimDueCents(claim, person);
      if (due === null) continue;
      // a settled claim keeps its parts as frozen with its due; otherwise each holder's part is
      // worked at the rate of their own grade in force on the claim's date
      const frozen = claim.status === 'SETTLED' && claim.settledDue !== null;
      for (const s of claim.shares) {
        const holder = personById.get(s.personId);
        if (holder === undefined) continue;
        const part = frozen ? applyRate(due, toCents(s.share)) : holderPartCents(claim, holder, s.share);
        // their grade has no rate: a part of 0.00, which keeps no figure for them
        if (part === null) continue;
        given.set(claim.id, (given.get(claim.id) ?? 0) + part);
        const into = taken.get(s.personId) ?? { settled: 0, open: 0 };
        if (claim.status === 'SETTLED') into.settled += part;
        else if (isOpen(claim)) into.open += part;
        taken.set(s.personId, into);
      }
    }
    return { given, taken };
  });

  /** The claim's due less the parts its holders take of it, in cents (null when it has no due). */
  function ownDueCents(claim: Claim, person: Person): number | null {
    const due = claimDueCents(claim, person);
    return due === null ? null : due - (shareParts.given.get(claim.id) ?? 0);
  }

  /** Whether the claim keeps a figure whatever the rates do: a settled or a stated one. */
  function keepsFigure(claim: Claim): boolean {
    return (claim.status === 'SETTLED' && claim.settledDue !== null) || (boundByStatement(claim) && claim.statedDue !== null);
  }

  /**
   * A person's due-total: the sum of the figures of their claims that count (OPEN and SETTLED; not
   * an unbound OPEN one dated within one of their holds),
   * each already rounded; 0.00 when nothing counts. When their grade has no rate on the sheet's
   * today it is null (n/a), unless a settled or stated claim, or one dated on or before today, keeps
   * a figure: then it is the sum of the figures there are.
   */
  function sumDueCents(person: Person): number | null {
    let sum = 0;
    let settledFigure = false;
    for (const claim of claimsByPerson.get(person.id) ?? []) {
      if (!countsLive(claim)) continue;
      const due = ownDueCents(claim, person);
      if (due === null) continue;
      sum += due;
      // a figure worked at a grade other than today's, or dated on or before today (at a rate that
      // has since ended), is kept whatever today's grade's rate does
      if (keepsFigure(claim) || gradeOn(person, claim.date) !== gradeOn(person, session.today) || claim.date <= session.today)
        settledFigure = true;
    }
    // a holder's parts of the claims shared with them are kept whatever their own rate does
    const taken = shareParts.taken.get(person.id);
    if (taken !== undefined) {
      sum += taken.settled + taken.open;
      settledFigure = true;
    }
    if (rateIn(rateLevels, gradeOn(person, session.today), session.today) === undefined && !settledFigure) return null;
    return sum;
  }

  /**
   * A person's due-total split by status, before the cap: the dues of their SETTLED claims that count
   * (at their frozen figures) and of their OPEN and PENDING ones that count, in cents; a claim with no
   * figure adds nothing. The two add up to their uncapped due-total. `scored` is the settled
   * part less corrections: the dues of their SETTLED claims that count and correct nothing.
   */
  function splitCents(person: Person): { settled: number; open: number; scored: number } {
    const split = { settled: 0, open: 0, scored: 0 };
    for (const claim of claimsByPerson.get(person.id) ?? []) {
      if (!countsLive(claim)) continue;
      const due = claimDueCents(claim, person) ?? 0;
      const own = ownDueCents(claim, person) ?? 0;
      if (claim.status === 'SETTLED') {
        split.settled += own;
        if (!claim.corrects) split.scored += due;
      } else if (isOpen(claim)) split.open += own;
    }
    // a holder's parts of the claims shared with them
    const taken = shareParts.taken.get(person.id);
    if (taken !== undefined) {
      split.settled += taken.settled;
      split.open += taken.open;
    }
    return split;
  }

  /**
   * A person's due split by age: the dues of their OPEN and PENDING claims that count, by the days
   * from the claim's date to the sheet's today — 0 to 30 (a claim dated after today too), 31 to 60,
   * and 61 or more — in cents.
   */
  function agedCents(person: Person): { upTo30: number; upTo60: number; over60: number } {
    const aged = { upTo30: 0, upTo60: 0, over60: 0 };
    for (const claim of claimsByPerson.get(person.id) ?? []) {
      if (!isOpen(claim) || !countsLive(claim)) continue;
      const due = claimDueCents(claim, person) ?? 0;
      const age = daysBetween(claim.date, session.today);
      if (age <= 30) aged.upTo30 += due;
      else if (age <= 60) aged.upTo60 += due;
      else aged.over60 += due;
    }
    return aged;
  }

  /**
   * A person's cap in cents: the one in force on the date of their latest claim that counts (on the
   * sheet's today when none does); null for none.
   */
  function capCents(person: Person): number | null {
    let latest = '';
    for (const claim of claimsByPerson.get(person.id) ?? []) {
      if (countsLive(claim) && claim.date > latest) latest = claim.date;
    }
    const cap = settingOn(session.dated, 'cap', latest === '' ? session.today : latest);
    return cap === null ? null : toCents(cap);
  }

  /**
   * The most a person's due-total can be: their cap less their cut total, not below 0;
   * null when there is no cap.
   */
  function roomCents(person: Person): number | null {
    const cap = capCents(person);
    return cap === null ? null : Math.max(0, cap - (cutCentsById.get(person.id) ?? 0));
  }

  /**
   * A person's due-total as it shows and adds up: the sum of their figures, held to the sheet's cap
   * less their cut total when there is a cap; n/a is not capped.
   */
  function personDueCents(person: Person): number | null {
    const sum = sumDueCents(person);
    const room = roomCents(person);
    return sum === null || room === null || sum <= room ? sum : room;
  }

  /** What the person's figures add up to above the cap less their cut total; 0 when within it, or n/a. */
  function excessCents(person: Person): number {
    const sum = sumDueCents(person);
    const room = roomCents(person);
    return sum === null || room === null || sum <= room ? 0 : sum - room;
  }

  // The sheet's periods; a claim belongs to the one whose dates contain its due-by, or to none.
  let periods = $state<Period[]>([]);

  /** A holiday added may have moved claims' due-bys: re-read them. */
  async function holidayAdded(): Promise<void> {
    try {
      claims = await listClaims(sheetId);
    } catch {
      // The claims shown stay as they were; re-loading the sheet reads them again.
    }
  }

  /** A plan's new amount may have reached its DRAFT claims: re-read them. */
  async function planAmountChanged(): Promise<void> {
    try {
      claims = await listClaims(sheetId);
    } catch {
      // The claims shown stay as they were; re-loading the sheet reads them again.
    }
  }

  function periodSaved(saved: Period): void {
    const i = periods.findIndex((p) => p.id === saved.id);
    if (i >= 0) periods[i] = saved;
    else periods.push(saved);
  }

  const personById = $derived(new Map(people.map((p) => [p.id, p])));

  /**
   * The claim's status at the end of `end` (YYYY-MM-DD), as its status log records it: the status of
   * its last log line dated on or before `end`; null when it has none (it was added after `end`).
   */
  function statusOn(claim: Claim, end: string): string | null {
    let status: string | null = null;
    for (const line of claim.log ?? []) {
      const m = /^(\S+) by .* on (\d{4}-\d{2}-\d{2}) due=\S+$/.exec(line);
      if (m && m[2] <= end) status = m[1];
    }
    return status;
  }

  /**
   * Whether the claim counts in a period's totals: by the status it had at the end of the period's
   * last day, OPEN, PENDING or SETTLED; not when it is deferred now, nor when it was open then and
   * is still open now, is dated within one of its person's holds (or its person's retirement date
   * has been reached) and no statement binds it.
   */
  function countsAtEnd(claim: Claim, end: string): boolean {
    const status = statusOn(claim, end);
    if (status === null || isDeferred(claim, session.today)) return false;
    if (status === 'SETTLED') return true;
    if (status !== 'OPEN' && status !== 'PENDING') return false;
    if (!isOpen(claim) || boundByStatement(claim)) return true;
    return !heldOut(claim);
  }

  /**
   * A person's due-total for a period: once it is closed or soft-closed, the figure fixed for them then (0.00 for
   * someone added since); otherwise the dues (as they are now) of their claims due by a day in it that
   * count by their status at the period's end.
   */
  function personPeriodDueCents(person: Person, period: Period): number {
    if (period.closed || period.soft) {
      const fixed = period.personTotals?.[String(person.id)];
      return fixed === undefined ? 0 : toCents(fixed);
    }
    let sum = 0;
    for (const claim of claimsByPerson.get(person.id) ?? []) {
      if (claim.dueBy < period.from || claim.dueBy > period.to || !countsAtEnd(claim, period.to)) continue;
      sum += claimDueCents(claim, person) ?? 0;
    }
    return sum;
  }

  /**
   * A person's carried figure for a period: once it is closed or soft-closed, the figure fixed for
   * them then (0.00 for someone added since); otherwise the dues (as they are now) of their claims
   * that count, belonging to a period that ends before this one starts, and still OPEN or PENDING at
   * this period's end by the status log, plus their opening balance pasted for it.
   */
  function personPeriodCarriedCents(person: Person, period: Period): number {
    if (period.closed || period.soft) {
      const fixed = period.personCarried?.[String(person.id)];
      return fixed === undefined ? 0 : toCents(fixed);
    }
    const opening = period.personOpenings?.[String(person.id)];
    let sum = opening === undefined ? 0 : toCents(opening);
    for (const claim of claimsByPerson.get(person.id) ?? []) {
      const own = periodOn(periods, claim.dueBy);
      if (!own || own.to >= period.from) continue;
      const status = statusOn(claim, period.to);
      if ((status !== 'OPEN' && status !== 'PENDING') || !countsAtEnd(claim, period.to)) continue;
      sum += claimDueCents(claim, person) ?? 0;
    }
    return sum;
  }

  /**
   * A period's classic due-total: once it is closed or soft-closed, the figure fixed then; otherwise
   * the dues (as they are now) of the claims due by a day in it whose status now is OPEN, PENDING or
   * SETTLED, leaving out a deferred one and an open one held out (dated within a hold of its person's, or of a person
   * whose retirement date has been reached) unless a statement binds it, as the live totals do.
   */
  function classicPeriodDueCents(period: Period): number {
    if (period.closed || period.soft) return period.closedTotal === null ? 0 : toCents(period.closedTotal);
    let sum = 0;
    for (const claim of claims) {
      if (claim.dueBy < period.from || claim.dueBy > period.to) continue;
      if (claim.status !== 'OPEN' && claim.status !== 'PENDING' && claim.status !== 'SETTLED') continue;
      // a deferred claim counts in no total until its deferral ends, as in the live totals
      if (isDeferred(claim, session.today)) continue;
      if (isOpen(claim) && !boundByStatement(claim) && heldOut(claim)) continue;
      const person = personById.get(claim.personId);
      if (person === undefined) continue;
      sum += claimDueCents(claim, person) ?? 0;
    }
    return sum;
  }

  // Everyone's due-total simply added up (not trimmed), skipping those with no rate (n/a).
  // Per grade, the due-totals of the people on it today (retired people left out), as the summary has them.
  const gradeDueCents = $derived.by(() => {
    const by = new Map<Grade, number>(session.grades.map((g) => [g, 0]));
    for (const person of people) {
      if (person.retiredFrom !== null) continue;
      const g = gradeOn(person, session.today);
      if (!by.has(g)) continue;
      by.set(g, (by.get(g) ?? 0) + (personDueCents(person) ?? 0));
    }
    return by;
  });
  const classicDueTotal = $derived(people.reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0));

  /** A period's due-total: the sum of the people's figures for it. */
  function periodDueCents(period: Period): number {
    return people.reduce((sum, person) => sum + personPeriodDueCents(person, period), 0);
  }

  /** How many claims belong to the period (due by a day in it), VOID and DELETED ones left out. */
  function periodClaimsCount(period: Period): number {
    return claims.filter((k) => k.status !== 'VOID' && k.status !== 'DELETED'
      && k.dueBy >= period.from && k.dueBy <= period.to).length;
  }

  /**
   * The name of the claim's period when it has a cap that the person's OPEN or PENDING claims due by a
   * day in it already reach; null when it has none or the cap is not reached.
   */
  function capped(claim: Claim): string | null {
    const period = periodOn(periods, claim.dueBy);
    if (!period || period.cap == null) return null;
    const held = claims.filter((k) => k.personId === claim.personId && (k.status === 'OPEN' || k.status === 'PENDING')
      && k.dueBy >= period.from && k.dueBy <= period.to).length;
    return held >= period.cap ? period.name : null;
  }

  // The periods in the order they are listed, by from-date.
  const sortedPeriods = $derived([...periods].sort((a, b) => a.from.localeCompare(b.from)));

  /** A claim's due-by: fixed when it was created, from the person's own terms, else their grade's then. */
  function dueBy(claim: Claim): string {
    return claim.dueBy;
  }

  /**
   * The date a claim's overdue time counts from: its due-by plus the grace days in force on its date
   * for its person's grade then (none: its due-by). The due-by shown is unchanged.
   */
  function overdueFrom(claim: Claim): string {
    const person = personById.get(claim.personId);
    if (person === undefined) return dueBy(claim);
    const grace = settingOn(session.dated, `grace-${gradeOn(person, claim.date)}`, claim.date);
    return grace === null ? dueBy(claim) : addDays(dueBy(claim), Number(grace));
  }

  /** Whether the claim is overdue: OPEN or PENDING and not deferred, with its due-by plus any grace before the sheet's today. */
  function overdue(claim: Claim): boolean {
    return isOpen(claim) && !isDeferred(claim, session.today) && overdueFrom(claim) < session.today;
  }

  /**
   * A person's score: their settled figures (the dues of their SETTLED claims that count and correct
   * nothing) divided
   * by 100, minus 5 for every overdue claim of theirs that counts, rounded half to even.
   */
  function scoreOf(settledCents: number, overdueCount: number): number {
    // work in hundredths of a point: settled cents over 100 points, so 10000 cents per point
    const units = settledCents - 50000 * overdueCount;
    const quotient = Math.floor(units / 10000);
    const rest = units - quotient * 10000;
    if (rest > 5000 || (rest === 5000 && quotient % 2 !== 0)) return quotient + 1;
    return quotient;
  }

  /** A person's band by their score: HIGH at or above the high threshold, MID at or above the mid one, else LOW; blank while either threshold is unset. */
  function bandOf(score: number): string {
    if (session.scoreMid === '' || session.scoreHigh === '') return '';
    if (score >= Number(session.scoreHigh)) return 'HIGH';
    if (score >= Number(session.scoreMid)) return 'MID';
    return 'LOW';
  }

  /** The overdue claims that count (not unbound ones dated within a hold of their person), with the sum of their dues. */
  function overdueOf(list: Claim[]): { count: number; cents: number } {
    let count = 0;
    let cents = 0;
    for (const claim of list) {
      if (!overdue(claim) || !countsLive(claim)) continue;
      const person = personById.get(claim.personId);
      count += 1;
      cents += person === undefined ? 0 : (claimDueCents(claim, person) ?? 0);
    }
    return { count, cents };
  }

  /**
   * A sheet total of the people's figures: added up, leaving out the single highest and the single
   * lowest when three or more people have a figure.
   */
  function trimmedSum(figures: number[]): number {
    const sum = figures.reduce((total, f) => total + f, 0);
    if (figures.length < 3) return sum;
    return sum - Math.max(...figures) - Math.min(...figures);
  }

  // The sheet's overdue claims (all of them counted) and its overdue-total, trimmed: every person has a figure.
  const sheetOverdue = $derived({
    count: overdueOf(claims).count,
    cents: trimmedSum(people.map((p) => overdueOf(claimsByPerson.get(p.id) ?? []).cents)),
  });

  // Everyone's due-total added up, skipping those with no rate (n/a), trimmed.
  const dueTotal = $derived(
    trimmedSum(people.map((p) => personDueCents(p)).filter((c): c is number => c !== null && c !== undefined)),
  );

  /** A crew's due-total: its lead's and its members' due-totals added up, skipping those with no rate (n/a). */
  function crewDueTotal(crew: Crew): string {
    const ids = [crew.leadId, ...crew.members.map((m) => m.personId)];
    let sum = 0;
    for (const id of ids) {
      const person = people.find((p) => p.id === id);
      const cents = person ? personDueCents(person) : null;
      if (cents !== null && cents !== undefined) sum += cents;
    }
    return formatCents(sum);
  }

  // The signed-in user's own figures: those of the person on the sheet with the user's name (by
  // name or alias, compared as names are: case and surrounding spaces ignored); null when none.
  const me = $derived.by(() => {
    const key = session.user.trim().toLowerCase();
    if (key === '') return undefined;
    return people.find((p) =>
      [p.name, ...(p.aliases ?? [])].some((n) => n.trim().toLowerCase() === key),
    );
  });
  const myFigures = $derived.by(() => {
    if (!me) return null;
    return {
      due: formatDue(personDueCents(me)),
      overdue: formatCents(overdueOf(claimsByPerson.get(me.id) ?? []).cents),
    };
  });

  // The sheet's crews, as the crews section loads them.
  let crews = $state<Crew[]>([]);

  // The signed-in user's crew total: the due-totals of the crews led by the person with the user's
  // name, added up; null when no such person leads a crew.
  const myCrewTotal = $derived.by(() => {
    if (!me) return null;
    const led = crews.filter((c) => c.leadId === me!.id);
    if (led.length === 0) return null;
    return formatCents(led.reduce((sum, c) => sum + toCents(crewDueTotal(c)), 0));
  });

  // Everyone's settled-total and open-total, each added up and trimmed: every person has a figure.
  const splitTotal = $derived.by(() => {
    const splits = people.map((p) => splitCents(p));
    return {
      settled: trimmedSum(splits.map((s) => s.settled)),
      open: trimmedSum(splits.map((s) => s.open)),
    };
  });

  // The sheet's due by age: everyone's age buckets, each simply added up (not trimmed).
  const agedTotal = $derived(
    people.reduce(
      (sum, p) => {
        const aged = agedCents(p);
        return {
          upTo30: sum.upTo30 + aged.upTo30,
          upTo60: sum.upTo60 + aged.upTo60,
          over60: sum.over60 + aged.over60,
        };
      },
      { upTo30: 0, upTo60: 0, over60: 0 },
    ),
  );

  // Every tag ever used on the sheet's claims, as the store last reported them; a tag a claim
  // carries now is always among the sheet's tags.
  let usedTags = $state<string[]>([]);
  // The sheet's void reasons, each with how many VOID claims were voided with it.
  let voidReasons = $state<VoidReason[]>([]);
  // The sheet's claim templates, by name.
  let templates = $state<Template[]>([]);

  function templateSaved(saved: Template): void {
    templates = [...templates.filter((t) => t.name !== saved.name), saved].sort((a, b) =>
      a.name < b.name ? -1 : a.name > b.name ? 1 : 0);
  }
  // Every claim's comment lines, by claim id, oldest first.
  let comments = $state<Record<number, string[]>>({});

  function claimCommented(claimId: number, lines: string[]): void {
    comments[claimId] = lines;
  }

  function claimVoided(reason: string): void {
    const entry = voidReasons.find((r) => r.reason === reason);
    if (entry) entry.voided += 1;
  }
  const sheetTags = $derived([...new Set([...usedTags, ...claims.flatMap((c) => c.tags ?? []),
    ...people.flatMap((p) => p.tags ?? [])])].sort());

  // Per tag, the dues of the claims that count which carry it, or whose person carries it, in
  // cents (a claim counts once in each of its own and its person's tags); a claim with no figure
  // adds nothing.
  const tagDue = $derived.by(() => {
    const by = new Map<string, number>(sheetTags.map((t) => [t, 0]));
    for (const claim of claims) {
      const person = personById.get(claim.personId);
      const carried = new Set([...(claim.tags ?? []), ...(person?.tags ?? [])]);
      if (carried.size === 0 || !countsLive(claim)) continue;
      const due = person === undefined ? 0 : (claimDueCents(claim, person) ?? 0);
      for (const tag of carried) by.set(tag, (by.get(tag) ?? 0) + due);
    }
    return by;
  });

  // Per calendar month (yyyy-mm) any claim on the sheet is dated in, oldest first, the dues of the
  // claims dated in it that count, in cents; a claim with no figure adds nothing.
  const monthDue = $derived.by(() => {
    const by = new Map<string, number>();
    for (const month of [...new Set(claims.map((c) => c.date.slice(0, 7)))].sort()) by.set(month, 0);
    for (const claim of claims) {
      if (!countsLive(claim)) continue;
      const person = personById.get(claim.personId);
      const due = person === undefined ? 0 : (claimDueCents(claim, person) ?? 0);
      const month = claim.date.slice(0, 7);
      by.set(month, (by.get(month) ?? 0) + due);
    }
    return by;
  });

  // Who names whom as a patron on this sheet.
  let patrons = $state<Patron[]>([]);

  const nameOf = $derived(new Map(people.map((p) => [p.id, p.name])));
  // Each person's name as the screen shows it: with the grade in force on the sheet's today.
  const shownNameOf = $derived(new Map(people.map((p) => [p.id, nameWithGrade(p, session.today)])));

  const patronIdsOf = $derived.by(() => {
    const by = new Map<number, number[]>();
    for (const p of patrons) {
      const list = by.get(p.personId);
      if (list) list.push(p.patronId);
      else by.set(p.personId, [p.patronId]);
    }
    return by;
  });

  /**
   * Each patron's share of a person, in hundredths: 100.00 split equally among the patrons in the
   * order they were named, each rounded half to even to two decimals, with the remainder (100.00
   * minus the shares added up) given to the first-named patron.
   */
  function patronShares(personId: number): { id: number; share: number }[] {
    const ids = patronIdsOf.get(personId) ?? [];
    const n = ids.length;
    if (n === 0) return [];
    const whole = 10000;
    let each = Math.floor(whole / n);
    const rest = whole - each * n;
    if (2 * rest > n || (2 * rest === n && each % 2 === 1)) each += 1;
    const shares = ids.map((id) => ({ id, share: each }));
    shares[0].share += whole - each * n;
    return shares;
  }

  /** A person's patrons as `<name> <share>`, sorted by name, comma and space separated. */
  function patronNames(personId: number): string {
    return patronShares(personId)
      .map(({ id, share }) => ({ name: nameOf.get(id) ?? '', shown: shownNameOf.get(id) ?? '', share }))
      .sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))
      .map(({ shown, share }) => `${shown} ${formatCents(share)}`)
      .join(', ');
  }

  /**
   * A person's backing: the sum over their patrons of the patron's settled figures over their
   * SETTLED claims dated within the 90 days up to and including the sheet's today, each at its
   * frozen figure, times the patron's share divided by 100, rounded half to even; 0 with none.
   */
  function backingCents(personId: number): number {
    const from = addDays(session.today, -89);
    // cents times hundredths of a percent, so 10000 of them make a cent
    let sum = 0;
    for (const { id, share } of patronShares(personId)) {
      const patron = personById.get(id);
      if (patron === undefined) continue;
      let figure = 0;
      for (const claim of claimsByPerson.get(id) ?? []) {
        if (claim.status !== 'SETTLED' || claim.date < from || claim.date > session.today) continue;
        figure += claimDueCents(claim, patron) ?? 0;
      }
      sum += figure * share;
    }
    const sign = sum < 0 ? -1 : 1;
    const abs = Math.abs(sum);
    let cents = Math.floor(abs / 10000);
    const rest = abs - cents * 10000;
    if (rest > 5000 || (rest === 5000 && cents % 2 === 1)) cents += 1;
    return sign * cents;
  }

  // The patron chosen on each person's row, and the error of the last add refused there.
  let patronChoice = $state<Record<number, string>>({});
  let patronErrors = $state<Record<number, string>>({});
  let addingPatron = $state<number | null>(null);

  async function submitPatron(person: Person): Promise<void> {
    if (addingPatron === person.id) return; // a second press before the first has answered
    delete patronErrors[person.id];
    delete personErrors[person.id];
    const patronId = Number(patronChoice[person.id] ?? '');
    if (!patronId) {
      patronErrors[person.id] = 'Choose a patron.';
      return;
    }
    addingPatron = person.id;
    try {
      patrons.push(await addPatron(sheetId, person.id, patronId));
      delete patronChoice[person.id];
    } catch (e) {
      patronErrors[person.id] =
        e instanceof HttpError && e.status === 409
          ? 'That person cannot be added: they are this person, or already a patron.'
          : 'Could not add this patron.';
    } finally {
      addingPatron = null;
    }
  }

  /** Whether a claim on the sheet other than `exceptId` carries `ref` (compared regardless of case). */
  function refTaken(ref: string, exceptId: number | null): boolean {
    const key = ref.trim().toLowerCase();
    return claims.some((c) => c.id !== exceptId && c.ref !== null && c.ref !== undefined && c.ref.toLowerCase() === key);
  }

  function claimSaved(saved: Claim): void {
    const i = claims.findIndex((c) => c.id === saved.id);
    if (i >= 0 && claims[i].personId !== saved.personId) {
      // moved to another person: listed as their newest claim, whatever its date
      claims.splice(i, 1);
      claims.unshift(saved);
    } else if (i >= 0) claims[i] = saved;
    else claims.unshift(saved);
  }

  // The claims selected for a bulk action, by claim id.
  let selectedClaims = $state<Record<number, boolean>>({});

  function selectClaim(id: number, on: boolean): void {
    if (on) selectedClaims[id] = true;
    else delete selectedClaims[id];
    bulkOpenError = '';
    bulkSettleError = '';
    bulkReassignError = '';
    bulkRedateError = '';
    bulkVoidError = '';
  }

  // The last bulk open's result: how many it opened and refused; null while none is shown.
  let bulkOpenResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkOpenError = $state('');
  let bulkOpening = $state(false);

  async function bulkOpen(): Promise<void> {
    if (bulkOpening) return; // a second press before the first has answered
    bulkOpenResult = null;
    bulkOpenError = '';
    const ids = Object.keys(selectedClaims).map(Number);
    bulkOpening = true;
    try {
      const done = await bulkOpenClaims(sheetId, ids);
      for (const claim of done.claims) claimSaved(claim);
      selectedClaims = {};
      bulkOpenResult = { opened: done.opened, refused: done.refused };
    } catch {
      bulkOpenError = 'Could not open the selected claims.';
    } finally {
      bulkOpening = false;
    }
  }

  // The last bulk settle's result: how many it settled and refused; null while none is shown.
  let bulkSettleResult = $state<{ settled: number; refused: number } | null>(null);
  let bulkSettleError = $state('');
  let bulkSettling = $state(false);

  async function bulkSettle(): Promise<void> {
    if (bulkSettling) return; // a second press before the first has answered
    bulkSettleResult = null;
    bulkSettleError = '';
    const ids = Object.keys(selectedClaims).map(Number);
    bulkSettling = true;
    try {
      const done = await bulkSettleClaims(sheetId, ids);
      for (const claim of done.claims) claimSaved(claim);
      selectedClaims = {};
      session.lastBatch = done.lastBatch;
      bulkSettleResult = { settled: done.settled, refused: done.refused };
    } catch {
      bulkSettleError = 'Could not settle the selected claims.';
    } finally {
      bulkSettling = false;
    }
  }

  // The person the selected claims are moved to ('' for none), and the last bulk move's result.
  let bulkReassignTo = $state('');
  let bulkReassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let bulkReassignError = $state('');
  let bulkReassigning = $state(false);

  async function bulkReassign(): Promise<void> {
    if (bulkReassigning) return; // a second press before the first has answered
    bulkReassignResult = null;
    bulkReassignError = '';
    const to = Number(bulkReassignTo);
    if (!to) {
      bulkReassignError = 'Choose the person to move the selected claims to.';
      return;
    }
    const ids = Object.keys(selectedClaims).map(Number);
    bulkReassigning = true;
    try {
      const done = await bulkReassignClaims(sheetId, ids, to);
      for (const moved of done.claims) {
        // each moved claim is listed as its person's newest claim
        const i = claims.findIndex((c) => c.id === moved.id);
        if (i >= 0) claims.splice(i, 1);
        claims.unshift(moved);
      }
      selectedClaims = {};
      bulkReassignResult = { reassigned: done.reassigned, refused: done.refused };
    } catch {
      bulkReassignError = 'Could not move the selected claims.';
    } finally {
      bulkReassigning = false;
    }
  }

  // The date the selected claims are re-dated to ('' for the sheet's today), and the last bulk re-date's result.
  let bulkRedateDate = $state('');
  let bulkRedateResult = $state<{ redated: number; refused: number } | null>(null);
  let bulkRedateError = $state('');
  let bulkRedating = $state(false);

  async function bulkRedate(): Promise<void> {
    if (bulkRedating) return; // a second press before the first has answered
    bulkRedateResult = null;
    bulkRedateError = '';
    const ids = Object.keys(selectedClaims).map(Number);
    bulkRedating = true;
    try {
      const done = await bulkRedateClaims(sheetId, ids, bulkRedateDate.trim());
      for (const claim of done.claims) claimSaved(claim);
      selectedClaims = {};
      bulkRedateResult = { redated: done.redated, refused: done.refused };
    } catch {
      bulkRedateError = 'Could not re-date the selected claims.';
    } finally {
      bulkRedating = false;
    }
  }

  // The reason the selected claims are voided with ('' for none), and the last bulk void's result.
  let bulkVoidReason = $state('');
  let bulkVoidResult = $state<{ voided: number; refused: number } | null>(null);
  let bulkVoidError = $state('');
  let bulkVoiding = $state(false);

  async function bulkVoid(): Promise<void> {
    if (bulkVoiding) return; // a second press before the first has answered
    bulkVoidResult = null;
    bulkVoidError = '';
    const ids = Object.keys(selectedClaims).map(Number);
    const reason = voidReasons.length > 0 ? bulkVoidReason : '';
    bulkVoiding = true;
    try {
      const done = await bulkVoidClaims(sheetId, ids, reason);
      for (const claim of done.claims) {
        claimSaved(claim);
        if (reason) claimVoided(reason);
      }
      selectedClaims = {};
      bulkVoidResult = { voided: done.voided, refused: done.refused };
    } catch {
      bulkVoidError = 'Could not void the selected claims.';
    } finally {
      bulkVoiding = false;
    }
  }

  // The error of the last action refused on each person's row, by person id.
  let personErrors = $state<Record<number, string>>({});
  let stating = $state<number | null>(null);

  // The date typed beside each person's statement button, by person id; blank takes it now.
  let statementAsOfs = $state<Record<number, string>>({});

  async function statement(person: Person): Promise<void> {
    if (stating === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const asOf = (statementAsOfs[person.id] ?? '').trim();
    if (asOf !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(asOf)) {
      personErrors[person.id] = 'Type a statement date as YYYY-MM-DD.';
      return;
    }
    stating = person.id;
    try {
      const taken = await takeStatement(sheetId, person.id, asOf);
      const i = people.findIndex((p) => p.id === taken.person.id);
      if (i >= 0) people[i] = taken.person;
      for (const claim of taken.claims) claimSaved(claim);
    } catch {
      personErrors[person.id] = 'Could not take a statement for this person.';
    } finally {
      // The date typed is for this submission only: it never carries into the next one.
      delete statementAsOfs[person.id];
      stating = null;
    }
  }

  let unstating = $state<number | null>(null);

  /** Cancel the person's last statement: the row shows the one before it (or none). */
  async function unstate(person: Person): Promise<void> {
    if (unstating === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    unstating = person.id;
    try {
      const done = await cancelStatement(sheetId, person.id);
      const i = people.findIndex((p) => p.id === done.person.id);
      if (i >= 0) people[i] = done.person;
      for (const claim of done.claims) claimSaved(claim);
    } catch {
      personErrors[person.id] = 'Could not cancel the last statement for this person.';
    } finally {
      unstating = null;
    }
  }

  // The alias typed on each person's row, by person id, and the person whose alias is being added.
  let aliasInputs = $state<Record<number, string>>({});
  let aliasing = $state<number | null>(null);

  /** Give the person the alias typed on their row; a blank one is refused there. */
  async function submitAlias(person: Person): Promise<void> {
    if (aliasing === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const alias = (aliasInputs[person.id] ?? '').trim();
    if (alias === '') {
      personErrors[person.id] = 'Type an alias.';
      return;
    }
    aliasing = person.id;
    try {
      const saved = await addAlias(sheetId, person.id, alias);
      const i = people.findIndex((p) => p.id === saved.id);
      if (i >= 0) people[i] = saved;
      aliasInputs[person.id] = '';
    } catch (e) {
      personErrors[person.id] =
        e instanceof HttpError && e.status === 409
          ? 'That alias is already a name or alias on this sheet.'
          : 'Could not add this alias.';
    } finally {
      aliasing = null;
    }
  }

  // The people the signed-in user watches, by id, and the person whose watch toggle is being saved.
  let watched = $state<Record<number, boolean>>({});
  let watching = $state<number | null>(null);

  // The due-totals of the people the signed-in user watches, added up, skipping those with no rate (n/a).
  const watchedDueTotal = $derived(
    formatCents(
      people
        .filter((p) => watched[p.id])
        .map((p) => personDueCents(p))
        .reduce<number>((sum, c) => (c !== null && c !== undefined ? sum + c : sum), 0),
    ),
  );

  /** Start or stop watching the person as the signed-in user. */
  async function toggleWatch(person: Person): Promise<void> {
    if (watching === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    watching = person.id;
    try {
      const saved = await setWatch(sheetId, person.id, !watched[person.id]);
      watched[person.id] = saved.watched;
    } catch {
      personErrors[person.id] = 'Could not change watching this person.';
    } finally {
      watching = null;
    }
  }

  let holding = $state<number | null>(null);

  // The hold form's dates, by person: from (blank: the sheet's today) and to (blank: no end).
  let holdFroms = $state<Record<number, string>>({});
  let holdTos = $state<Record<number, string>>({});

  /** Add a hold on the person over the dates the form gives. */
  async function addHold(person: Person): Promise<void> {
    if (holding === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const from = (holdFroms[person.id] ?? '').trim();
    const to = (holdTos[person.id] ?? '').trim();
    if (from !== '' && to !== '' && to < from) {
      personErrors[person.id] = "A hold's to-date is on or after its from-date.";
      return;
    }
    holding = person.id;
    try {
      const saved = await holdPerson(sheetId, person.id, from, to);
      const i = people.findIndex((p) => p.id === saved.id);
      if (i >= 0) people[i] = saved;
      holdFroms[person.id] = '';
      holdTos[person.id] = '';
    } catch {
      personErrors[person.id] = 'Could not put this person on hold.';
    } finally {
      holding = null;
    }
  }

  // Snapshot comparison: per person, in list order, the due-total snapshotted for the from-date and
  // the one for the to-date (or their due-total now when the to-date is blank).
  let snapshotFrom = $state('');
  let snapshotTo = $state('');
  let snapshotLines = $state<string[] | null>(null);

  /** The due-total of the person's latest snapshot taken for `day`, or '' when there is none. */
  function snapshotFor(person: Person, day: string): string {
    let found = '';
    for (const line of person.snapshots) {
      const sp = line.indexOf(' ');
      if (line.slice(0, sp) === day) found = line.slice(sp + 1);
    }
    return found;
  }

  async function compareSnapshots(): Promise<void> {
    const from = snapshotFrom.trim();
    const to = snapshotTo.trim();
    snapshotLines = null;
    // the snapshots are re-read from the store: a today change takes them for everyone
    let stored: Person[];
    try {
      stored = await listPeople(sheetId);
    } catch {
      stored = people;
    }
    const current = new Map(people.map((p) => [p.id, p]));
    snapshotLines = stored.map((person) => {
      const then = from === '' ? '' : snapshotFor(person, from);
      const now = to === '' ? formatDue(personDueCents(current.get(person.id) ?? person)) : snapshotFor(person, to);
      return [person.name, then, now].join(' ').trim();
    });
  }

  // The people listed: retired people (anyone with a retirement date) only when asked for. Their
  // claims count in every total whether or not they are listed.
  // A restricted user is shown only the person with their name and the people of the crews that
  // person leads or belongs to; every total is still over everyone.
  const listed = $derived(
    (showRetired ? people : people.filter((p) => p.retiredFrom === null)).filter(
      (p) => visibleIds === null || visibleIds.has(p.id),
    ),
  );

  // The signed-in user's role on the sheet; null until read. Read each time the sheet loads, and
  // again when the user or the as-of date changes. No row is shown until it is known.
  let myRole = $state<RoleName | null>(null);
  $effect(() => {
    const id = sheetId;
    void session.user;
    void session.asOf;
    let stale = false;
    myRole = null;
    loadMyRole(id)
      .then((r) => {
        if (!stale) myRole = r.role;
      })
      .catch(() => {
        if (!stale) myRole = 'clerk';
      });
    return () => {
      stale = true;
    };
  });

  // The ids of the people a restricted user is shown (see above); null when every row is shown. An
  // empty set while the role is not yet known.
  // The people this screen added since the sheet was loaded: a restricted user sees what they just
  // added until the sheet is next loaded, when only their own and their crews' people are listed.
  let addedHere = $state<Record<number, true>>({});

  const visibleIds = $derived.by((): Set<number> | null => {
    if (myRole === null) return new Set<number>();
    if (myRole !== 'restricted') return null;
    const ids = new Set<number>(Object.keys(addedHere).map(Number));
    if (!me) return ids;
    ids.add(me.id);
    for (const crew of crews) {
      const inCrew = crew.leadId === me.id || crew.members.some((m) => m.personId === me.id);
      if (!inCrew) continue;
      if (crew.leadId !== null) ids.add(crew.leadId);
      for (const m of crew.members) ids.add(m.personId);
    }
    return ids;
  });

  // The people listed in the order this user's screen sorts them; only what is shown changes, every
  // action and total still goes by list order. Equal keys keep list order (the sort is stable).
  const sortedListed = $derived.by(() => {
    if (sortKey === 'added') return listed;
    const keyed = listed.map((person, index) => ({ person, index, key: sortKeyOf(person) }));
    keyed.sort((a, b) => compareKeys(a.key, b.key) || a.index - b.index);
    return keyed.map((k) => k.person);
  });

  /** A person's key for the chosen sort: a name compared as names are (case and surrounding spaces
   *  ignored), today's grade, or the due-total in cents (null for n/a, which goes last). */
  function sortKeyOf(person: Person): string | number | null {
    if (sortKey === 'name') return person.name.trim().toLowerCase();
    if (sortKey === 'grade') return session.grades.indexOf(gradeOn(person, session.today));
    return personDueCents(person) ?? null;
  }

  function compareKeys(a: string | number | null, b: string | number | null): number {
    if (a === b) return 0;
    if (a === null) return 1;
    if (b === null) return -1;
    return a < b ? -1 : 1;
  }

  /** Download the people as CSV: everyone in list order, retired people included, as the list shows
   *  them today — the as-of date's figures while one is set. */
  async function exportPeople(): Promise<void> {
    await loaded;
    const rows = people.map((person) => [
      person.name,
      gradeOn(person, session.today),
      person.retiredFrom ?? '',
      formatDue(personDueCents(person)),
    ]);
    downloadCsv(`people-${sheetId}.csv`, toCsv([['name', 'grade', 'retired-from', 'due-total'], ...rows]));
  }

  /** Download the claims as CSV: people in list order (retired people included), each person's
   *  claims oldest first, with the figures as the claim list shows them (as of the as-of date while
   *  one is set). */
  async function exportClaims(): Promise<void> {
    await loaded;
    const rows = people.flatMap((person) =>
      [...(claimsByPerson.get(person.id) ?? [])].reverse().map((claim) => [
        person.name,
        claim.number === null || claim.number === undefined ? '' : String(claim.number),
        claim.date,
        claim.amount,
        formatDue(claimDueCents(claim, person)),
        claim.status,
        periodOn(periods, claim.dueBy)?.name ?? '',
      ]),
    );
    downloadCsv(
      `claims-${sheetId}.csv`,
      toCsv([['person', 'number', 'date', 'amount', 'due', 'status', 'period'], ...rows]),
    );
  }

  /** Download the period figures as CSV: people in list order (retired people included), each
   *  person's periods in the order they were added, with the due-total and carried figure as the
   *  person's row shows them. */
  async function exportPeriods(): Promise<void> {
    await loaded;
    const added = [...periods].sort((a, b) => a.id - b.id);
    const rows = people.flatMap((person) =>
      added.map((period) => [
        person.name,
        period.name,
        formatCents(personPeriodDueCents(person, period)),
        formatCents(personPeriodCarriedCents(person, period)),
      ]),
    );
    downloadCsv(`periods-${sheetId}.csv`, toCsv([['person', 'period', 'figure', 'carried'], ...rows]));
  }

  /** Download the people of the whole tree as CSV: this sheet's people first in list order, then
   *  the other sheets' of its tree by sheet id, each with their grade today and due-total. */
  async function exportTree(): Promise<void> {
    await loaded;
    const rows = (await listTreePeople(sheetId)).map((p) => [p.sheet, p.name, p.grade, p.dueTotal]);
    downloadCsv(`tree-${sheetId}.csv`, toCsv([['sheet', 'name', 'grade', 'due-total'], ...rows]));
  }

  /** Download the policy versions as CSV, oldest first: each version with how many claims it is
   *  the policy version of (a claim's version is how many versions take effect on or before its
   *  date; DELETED claims left out) and those claims' dues added up, as the claim list shows them. */
  async function exportPolicy(): Promise<void> {
    await loaded;
    const versions = await listPolicyVersions(sheetId);
    const byId = new Map(people.map((person) => [person.id, person]));
    const counts = versions.map(() => 0);
    const dues = versions.map(() => 0);
    for (const claim of claims) {
      if (claim.status === 'DELETED') continue;
      const n = versions.filter((v) => !v.from || v.from <= claim.date).length;
      if (n === 0) continue;
      counts[n - 1]++;
      const person = byId.get(claim.personId);
      dues[n - 1] += (person ? claimDueCents(claim, person) : null) ?? 0;
    }
    const rows = versions.map((v, i) => [String(v.version), v.from, v.key, v.value, String(counts[i]), formatCents(dues[i])]);
    downloadCsv(`policy-${sheetId}.csv`, toCsv([['version', 'from', 'key', 'value', 'claims', 'due-total'], ...rows]));
  }

  /** Download the person's statement as CSV: the claims their last statement bound, oldest first,
   *  with the bound figure as the claim shows it. */
  async function exportStatement(person: Person): Promise<void> {
    delete personErrors[person.id];
    delete patronErrors[person.id];
    await loaded;
    const rows = [...(claimsByPerson.get(person.id) ?? [])]
      .reverse()
      .filter((claim) => boundByStatement(claim))
      .map((claim) => [
        claim.number === null || claim.number === undefined ? '' : String(claim.number),
        claim.date,
        claim.amount,
        formatDue(claimDueCents(claim, person)),
        claim.status,
      ]);
    downloadCsv(
      `statement-${sheetId}-${person.id}.csv`,
      toCsv([['number', 'date', 'amount', 'figure', 'status'], ...rows]),
    );
  }

  /** Download the person's row as CSV: one line per cell, with the value as the row shows it. */
  function exportPerson(person: Person): void {
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const split = splitCents(person);
    const personOverdue = overdueOf(claimsByPerson.get(person.id) ?? []);
    const cells: [string, string][] = [
      ['person-name', nameWithGrade(person, session.today)],
      ['person-grade', gradeOn(person, session.today)],
      ['person-claimed', fig(formatCents(claimedCents(person.id)))],
      ['person-due-total', fig(formatDue(personDueCents(person)))],
      ['person-statement-count', String(person.statementCount)],
      ['person-overdue-total', fig(formatCents(personOverdue.cents))],
      ['person-hold', person.held ? 'yes' : 'no'],
      ['person-retired', person.retiredFrom !== null ? 'yes' : 'no'],
      ['person-aliases', (person.aliases ?? []).join(', ')],
      ['person-score', String(scoreOf(split.scored, personOverdue.count) || 0)],
    ];
    downloadCsv(`person-${sheetId}-${person.id}.csv`, toCsv([['cell', 'value'], ...cells]));
  }

  let moving = $state<number | null>(null);

  /** Swap the person with the one above or below them in the list. */
  async function move(person: Person, direction: 'up' | 'down'): Promise<void> {
    if (moving === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    moving = person.id;
    try {
      people = await movePerson(sheetId, person.id, direction);
    } catch {
      personErrors[person.id] =
        direction === 'up' ? 'The top person cannot move up.' : 'The bottom person cannot move down.';
    } finally {
      moving = null;
    }
  }

  // The grade chosen in each person's row select, by person id; unset shows the grade in force.
  let inlineGrades = $state<Record<number, Grade>>({});
  let inlineGrading = $state<number | null>(null);

  /** Save the row's chosen grade from the sheet's today, exactly as the person form would. */
  async function saveInlineGrade(person: Person): Promise<void> {
    if (inlineGrading === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const chosen = inlineGrades[person.id] ?? gradeOn(person, session.today);
    const input = {
      name: person.name,
      grade: chosen,
      gradeFrom: '',
      contact: person.contact ?? '',
      tags: (person.tags ?? []).join(', '),
    };
    inlineGrading = person.id;
    try {
      const saved = await updatePerson(sheetId, person.id, input, person.version);
      const i = people.findIndex((p) => p.id === saved.id);
      if (i >= 0) people[i] = saved;
      delete inlineGrades[person.id];
    } catch (e) {
      if (e instanceof StaleEditError) {
        const i = people.findIndex((p) => p.id === e.current.id);
        if (i >= 0) people[i] = e.current;
        personErrors[person.id] = 'Someone else has saved this person; their values are now shown.';
      } else {
        personErrors[person.id] = 'Could not save the grade for this person.';
      }
    } finally {
      inlineGrading = null;
    }
  }

  // The retire-from date typed on each person's row, by person id; blank is the sheet's today.
  let retireDates = $state<Record<number, string>>({});
  let retiring = $state<number | null>(null);

  async function retire(person: Person): Promise<void> {
    if (retiring === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const from = (retireDates[person.id] ?? '').trim();
    if (from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      personErrors[person.id] = 'Type a retirement date as YYYY-MM-DD.';
      return;
    }
    retiring = person.id;
    try {
      const saved = await retirePerson(sheetId, person.id, from);
      const i = people.findIndex((p) => p.id === saved.id);
      if (i >= 0) people[i] = saved;
      delete retireDates[person.id];
    } catch {
      personErrors[person.id] = 'Could not retire this person.';
    } finally {
      retiring = null;
    }
  }

  // The flag reason and until-date typed on each person's row, by person id, and the row being flagged.
  let flagReasons = $state<Record<number, string>>({});
  let flagUntils = $state<Record<number, string>>({});
  let flagging = $state<number | null>(null);

  /** The reason the person's flag shows: while the sheet's today is on or before its until-date. */
  function flagShown(person: Person): string {
    return person.flagReason !== null && person.flagUntil !== null && session.today <= person.flagUntil
      ? person.flagReason
      : '';
  }

  async function flag(person: Person): Promise<void> {
    if (flagging === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const reason = (flagReasons[person.id] ?? '').trim();
    const until = (flagUntils[person.id] ?? '').trim();
    if (reason === '') {
      personErrors[person.id] = 'Type a reason to flag this person.';
      return;
    }
    if (until !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      personErrors[person.id] = 'Type an until date as YYYY-MM-DD.';
      return;
    }
    flagging = person.id;
    try {
      const saved = await flagPerson(sheetId, person.id, reason, until);
      const i = people.findIndex((p) => p.id === saved.id);
      if (i >= 0) people[i] = saved;
      delete flagReasons[person.id];
      delete flagUntils[person.id];
    } catch {
      personErrors[person.id] = 'Could not flag this person: only a steward may.';
    } finally {
      flagging = null;
    }
  }

  // The approver typed on each person's row, by person id, and the row whose approver is being saved.
  let approverInputs = $state<Record<number, string>>({});
  let savingApprover = $state<number | null>(null);

  async function saveApprover(person: Person): Promise<void> {
    if (savingApprover === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    savingApprover = person.id;
    try {
      const saved = await setPersonApprover(sheetId, person.id, (approverInputs[person.id] ?? '').trim());
      const i = people.findIndex((p) => p.id === saved.id);
      if (i >= 0) people[i] = saved;
      delete approverInputs[person.id];
    } catch {
      personErrors[person.id] = 'Could not set this person\'s approver.';
    } finally {
      savingApprover = null;
    }
  }

  let unretiring = $state<number | null>(null);

  async function unretire(person: Person): Promise<void> {
    if (unretiring === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    unretiring = person.id;
    try {
      const saved = await unretirePerson(sheetId, person.id);
      const i = people.findIndex((p) => p.id === saved.id);
      if (i >= 0) people[i] = saved;
    } catch {
      personErrors[person.id] = 'Could not unretire this person: they are not retired.';
    } finally {
      unretiring = null;
    }
  }

  // The person chosen on each row to merge that person into, by person id, and the row being merged.
  let mergeChoice = $state<Record<number, string>>({});
  let merging = $state<number | null>(null);
  // Bumped after a merge, so the pools are read again with their moved members.
  let poolsVersion = $state(0);
  // The sheet's pools as the pools section last read them, for each person's cut total.
  let pools = $state<Pool[]>([]);

  // Each person's cut total in cents: their cuts across every pool they are a member of, added up
  // (a pool that shows no cuts adds nothing).
  const cutCentsById = $derived.by(() => {
    const by = new Map<number, number>();
    for (const pool of pools) {
      for (const m of pool.members) {
        if (m.personId === null || m.cut === '') continue;
        by.set(m.personId, (by.get(m.personId) ?? 0) + toCents(m.cut));
      }
    }
    return by;
  });

  /** Re-read the pools: a crew is also a pool, so adding one or a member to one changes them. */
  async function reloadPools(): Promise<void> {
    try {
      pools = await listPools(sheetId);
    } catch {
      // the pools section shows what it last read
    }
  }

  // The sheet's cut total: everyone's cut totals added up, trimmed (every person has a figure).
  const cutTotal = $derived(trimmedSum(people.map((p) => cutCentsById.get(p.id) ?? 0)));

  /** Merge the person into the one chosen on their row; then re-read what the merge moved. */
  async function merge(person: Person): Promise<void> {
    if (merging === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const into = Number(mergeChoice[person.id] ?? '');
    if (!into) {
      personErrors[person.id] = 'Choose the person to merge into.';
      return;
    }
    merging = person.id;
    try {
      await mergePerson(sheetId, person.id, into);
      [people, claims, patrons] = await Promise.all([listPeople(sheetId), listClaims(sheetId), listPatrons(sheetId)]);
      await reloadPlans();
      delete mergeChoice[person.id];
      delete selectedPeople[person.id];
      poolsVersion++;
    } catch (e) {
      personErrors[person.id] =
        e instanceof HttpError && e.status === 403
          ? 'Only a steward can merge people.'
          : e instanceof HttpError && e.status === 409
            ? 'These people cannot be merged: they are the same person, or one of them is retired.'
            : 'Could not merge this person.';
    } finally {
      merging = null;
    }
  }

  /** Undo the last merge into the person (whoever made it, on the day it was made); then re-read the sheet. */
  async function mergeUndo(person: Person): Promise<void> {
    if (merging === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    merging = person.id;
    try {
      await undoMerge(sheetId, person.id);
      [people, claims, patrons] = await Promise.all([listPeople(sheetId), listClaims(sheetId), listPatrons(sheetId)]);
      await reloadPlans();
      poolsVersion++;
    } catch (e) {
      personErrors[person.id] =
        e instanceof HttpError && e.status === 403
          ? 'Only whoever made the merge can undo it.'
          : e instanceof HttpError && e.status === 409
            ? 'This merge cannot be undone: there is none, it was made on an earlier day, or the name is now in use.'
            : 'Could not undo the merge.';
    } finally {
      merging = null;
    }
  }

  // The sheet id typed on each row to transfer that person to, by person id, and the row being transferred.
  let transferTo = $state<Record<number, string>>({});
  let transferring = $state<number | null>(null);

  /** Transfer the person to the sheet typed on their row; then re-read what they left behind. */
  async function transfer(person: Person): Promise<void> {
    if (transferring === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    const to = (transferTo[person.id] ?? '').trim();
    if (!to) {
      personErrors[person.id] = 'Type the id of the sheet to transfer to.';
      return;
    }
    transferring = person.id;
    try {
      await transferPerson(sheetId, person.id, to);
      [people, claims, patrons] = await Promise.all([listPeople(sheetId), listClaims(sheetId), listPatrons(sheetId)]);
      await reloadPlans();
      delete transferTo[person.id];
      delete selectedPeople[person.id];
      poolsVersion++;
    } catch (e) {
      personErrors[person.id] =
        e instanceof HttpError && e.status === 403
          ? 'Only a steward can transfer people.'
          : e instanceof HttpError && e.status === 404
            ? 'There is no sheet with that id.'
            : e instanceof HttpError && e.status === 409
              ? 'This person cannot be transferred there: they are retired, it is this sheet, a name, alias or contact is already on it, or the person they would merge into is retired.'
              : 'Could not transfer this person.';
    } finally {
      transferring = null;
    }
  }

  /** Undo the transfer that brought the person here: they go back to the sheet they came from. */
  async function transferUndo(person: Person): Promise<void> {
    if (transferring === person.id) return; // a second press before the first has answered
    delete personErrors[person.id];
    delete patronErrors[person.id];
    transferring = person.id;
    try {
      await undoTransfer(sheetId, person.id);
      [people, claims, patrons] = await Promise.all([listPeople(sheetId), listClaims(sheetId), listPatrons(sheetId)]);
      await reloadPlans();
      delete transferTo[person.id];
      delete selectedPeople[person.id];
      poolsVersion++;
    } catch (e) {
      personErrors[person.id] =
        e instanceof HttpError && e.status === 403
          ? 'Only a steward can undo a transfer.'
          : e instanceof HttpError && e.status === 409
            ? 'This transfer cannot be undone: the person did not arrive by transfer, it is no longer the day they arrived, or they cannot go back.'
            : 'Could not undo this transfer.';
    } finally {
      transferring = null;
    }
  }

  // The people selected for a bulk action, by person id.
  let selectedPeople = $state<Record<number, boolean>>({});

  function selectPerson(id: number, on: boolean): void {
    if (on) selectedPeople[id] = true;
    else delete selectedPeople[id];
    bulkGradeError = '';
    bulkRetireError = '';
    bulkHoldError = '';
    delete personErrors[id]; // the next action on the row clears its error
  }

  // The bulk grade bar: a grade, a from-date (blank: the sheet's today), and the last result.
  let bulkGradeChoice = $state<Grade>('A');
  let bulkGradeFrom = $state('');
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGrading = $state(false);

  /** Give every selected person the chosen grade from the chosen date, in list order. */
  async function bulkGrade(): Promise<void> {
    if (bulkGrading) return; // a second press before the first has answered
    bulkGraded = null;
    bulkGradeError = '';
    const ids = people.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    if (ids.length === 0) {
      bulkGradeError = 'Select at least one person.';
      return;
    }
    const from = bulkGradeFrom.trim();
    if (from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      bulkGradeError = 'Type a from-date as YYYY-MM-DD.';
      return;
    }
    bulkGrading = true;
    try {
      const done = await bulkGradePeople(sheetId, ids, bulkGradeChoice, from);
      for (const saved of done.people) {
        const i = people.findIndex((p) => p.id === saved.id);
        if (i >= 0) people[i] = saved;
      }
      selectedPeople = {};
      bulkGradeFrom = '';
      bulkGraded = done.changed;
    } catch {
      bulkGradeError = 'Could not grade the selected people.';
    } finally {
      bulkGrading = false;
    }
  }

  // The bulk retire bar: a from-date (blank: the sheet's today), and the last result.
  let bulkRetireFrom = $state('');
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');
  let bulkRetiring = $state(false);

  /** Retire every selected person from the chosen date, in list order, as each row's retire does. */
  async function bulkRetire(): Promise<void> {
    if (bulkRetiring) return; // a second press before the first has answered
    bulkRetired = null;
    bulkRetireError = '';
    const ids = people.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    if (ids.length === 0) {
      bulkRetireError = 'Select at least one person.';
      return;
    }
    const from = bulkRetireFrom.trim();
    if (from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      bulkRetireError = 'Type a retirement date as YYYY-MM-DD.';
      return;
    }
    bulkRetiring = true;
    try {
      const done = await bulkRetirePeople(sheetId, ids, from);
      for (const saved of done.people) {
        const i = people.findIndex((p) => p.id === saved.id);
        if (i >= 0) people[i] = saved;
      }
      selectedPeople = {};
      bulkRetireFrom = '';
      bulkRetired = done.retired;
    } catch {
      bulkRetireError = 'Could not retire the selected people.';
    } finally {
      bulkRetiring = false;
    }
  }

  // The bulk hold bar: a from-date (blank: the sheet's today), a to-date (blank: no end), and the last result.
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');
  let bulkHolding = $state(false);

  /** Hold every selected person over the chosen dates, in list order, as each row's hold does. */
  async function bulkHold(): Promise<void> {
    if (bulkHolding) return; // a second press before the first has answered
    bulkHeld = null;
    bulkHoldError = '';
    const ids = people.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    if (ids.length === 0) {
      bulkHoldError = 'Select at least one person.';
      return;
    }
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    const isDate = (d: string) => d === '' || /^\d{4}-\d{2}-\d{2}$/.test(d);
    if (!isDate(from) || !isDate(to)) {
      bulkHoldError = 'Type a hold\'s dates as YYYY-MM-DD.';
      return;
    }
    if (from !== '' && to !== '' && to < from) {
      bulkHoldError = 'A hold\'s to-date is on or after its from-date.';
      return;
    }
    bulkHolding = true;
    try {
      const done = await bulkHoldPeople(sheetId, ids, from, to);
      for (const saved of done.people) {
        const i = people.findIndex((p) => p.id === saved.id);
        if (i >= 0) people[i] = saved;
      }
      selectedPeople = {};
      bulkHoldFrom = '';
      bulkHoldTo = '';
      bulkHeld = done.held;
    } catch {
      bulkHoldError = 'Could not hold the selected people.';
    } finally {
      bulkHolding = false;
    }
  }

  // The one person form: adds a person, or saves the person being edited (`editingId`), as of the
  // version of that person the editor loaded (`editingVersion`).
  let editingId = $state<number | null>(null);
  let editingVersion = 0;
  let name = $state('');
  let grade = $state<Grade>('A');
  // The date the form's grade applies from; blank is the sheet's today.
  let gradeFrom = $state('');
  // The person's own terms in days; blank for none.
  let terms = $state('');
  // The date the form's terms apply from; blank is the beginning of time.
  let termsFrom = $state('');
  // The terms the open editor showed when it opened: saved unchanged and undated, they are left as
  // they are (the terms in force may be dated, not the person's terms from the beginning of time).
  let editingTerms = '';
  // The person's contact; blank for none.
  let contact = $state('');
  // The person's tags, comma separated; blank for none.
  let tags = $state('');
  let formError = $state('');
  let saving = $state(false);

  // Settled once the sheet's contents are first read (as of the screen's as-of date when one is
  // set), so an export taken straight after a load lists them, not the screen before it.
  let markLoaded = (): void => {};
  const loaded = new Promise<void>((resolve) => (markLoaded = resolve));

  onMount(async () => {
    try {
      let watchIds: number[];
      [people, claims, rates, inherited, periods, patrons, watchIds, usedTags, voidReasons, comments, templates] = await Promise.all([
        listPeople(sheetId),
        listClaims(sheetId),
        listRates(sheetId),
        listInheritedRates(sheetId),
        listPeriods(sheetId),
        listPatrons(sheetId),
        listWatches(sheetId),
        listTags(sheetId),
        listVoidReasons(sheetId),
        listComments(sheetId),
        listTemplates(sheetId),
      ]);
      watched = Object.fromEntries(watchIds.map((id) => [id, true]));
      plans = await listPlans(sheetId);
    } catch {
      listError = 'Could not load the people on this sheet.';
    }
    markLoaded();
    await tick();
    onready?.(sheetId);
  });

  // The quick-add bar: a name and an amount make a draft claim, adding the person when new.
  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickSaving = $state(false);

  async function submitQuick(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickSaving) return; // a second submit before the first has answered
    quickError = '';
    if (quickName.trim() === '') {
      quickError = 'A name is required.';
      return;
    }
    if (quickAmount.trim() === '') {
      quickError = 'An amount is required.';
      return;
    }
    quickSaving = true;
    try {
      const done = await quickAdd(sheetId, { name: quickName, amount: quickAmount });
      if (done.added && !people.some((p) => p.id === done.added!.id)) people.push(done.added);
      if (done.added) addedHere[done.added.id] = true;
      claimSaved(done.claim);
      quickName = '';
      quickAmount = '';
    } catch (e) {
      quickError =
        e instanceof HttpError && e.status === 409
          ? 'That claim cannot be added: it would be due by a day in a closed period, the person is retired before it, or the name is taken.'
          : e instanceof HttpError && e.status === 400
            ? 'Check the name and the amount (0.00 or more, at most two decimals).'
            : 'Could not add this claim.';
    } finally {
      quickSaving = false;
    }
  }

  // The paste box: lines of name,amount,date,note each add (or update the matching DRAFT of) a claim for a
  // person on the sheet and open it; the count is how many lines went through.
  let pasteText = $state('');
  let pasteError = $state('');
  let pasteAdded = $state<number | null>(null);
  let pasting = $state(false);

  async function submitPaste(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pasting) return; // a second submit before the first has answered
    pasteError = '';
    pasteAdded = null;
    if (pasteText.trim() === '') {
      pasteError = 'Paste at least one line of name,amount,date,note.';
      return;
    }
    pasting = true;
    try {
      const done = await pasteClaims(sheetId, pasteText);
      for (const claim of done.claims) claimSaved(claim);
      pasteAdded = done.added;
      pasteText = '';
    } catch (e) {
      pasteError =
        e instanceof HttpError && e.status === 409
          ? 'Nothing was added: a reference is already used on the sheet or given twice, a name is not on the sheet, a claim would be due by a day in a closed period, a person is retired before it, an amount is negative, a line matches a claim that is no longer a DRAFT, or a claim could not be opened (a note is required, or a period is at its cap).'
          : e instanceof HttpError && e.status === 400
            ? 'Nothing was added: check every line is name,amount,date,note (amount 0.00 or more, at most two decimals; date YYYY-MM-DD or blank).'
            : e instanceof HttpError && e.status === 403
              ? 'Nothing was added: your role may not open these claims.'
              : 'Could not add these claims.';
    } finally {
      pasting = false;
    }
  }

  // The opening balances box: lines of name,period,amount each add to a person's carried figure for
  // a period, all or none; the count is how many lines went through.
  let openingText = $state('');
  let openingError = $state('');
  let openingAdded = $state<number | null>(null);
  let openingBusy = $state(false);

  async function submitOpenings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (openingBusy) return; // a second submit before the first has answered
    openingError = '';
    openingAdded = null;
    if (openingText.trim() === '') {
      openingError = 'Paste at least one line of name,period,amount.';
      return;
    }
    openingBusy = true;
    try {
      const done = await pasteOpenings(sheetId, openingText);
      openingAdded = done.added;
      openingText = '';
      periods = await listPeriods(sheetId);
    } catch (e) {
      openingError =
        e instanceof HttpError && e.status === 409
          ? 'Nothing was added: a name or a period is not on the sheet.'
          : e instanceof HttpError && e.status === 400
            ? 'Nothing was added: check every line is name,period,amount (amount 0.00 or more, at most two decimals).'
            : e instanceof HttpError && e.status === 403
              ? 'Nothing was added: your role may not change this sheet.'
              : 'Could not add these opening balances.';
    } finally {
      openingBusy = false;
    }
  }

  // The year-end rollover: a steward rolls a fiscal year over into the next.
  let rolloverYearText = $state('');
  let rolloverError = $state('');
  /** How many periods the last rollover made; blank while one runs. */
  let rolloverMade = $state('');
  let rollingOver = $state(false);

  async function submitRollover(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (rollingOver) return; // a second press before the first has answered
    rolloverError = '';
    rolloverMade = '';
    const y = rolloverYearText.trim();
    if (!/^\d{4}$/.test(y)) {
      rolloverError = 'Type the fiscal year as YYYY.';
      return;
    }
    rollingOver = true;
    try {
      const done = await rolloverYear(sheetId, y);
      periods = await listPeriods(sheetId);
      rolloverMade = String(done.made);
    } catch (e) {
      rolloverError =
        e instanceof HttpError && e.status === 403
          ? 'Only a steward may roll the year over.'
          : e instanceof HttpError && e.status === 409
            ? 'That fiscal year has no periods.'
            : e instanceof HttpError && e.status === 400
              ? 'Type the fiscal year as YYYY.'
              : 'Could not roll the year over.';
    } finally {
      rollingOver = false;
    }
  }

  /** The steward who made the last rollover undoes it, on the same sheet-today. */
  async function undoLastRollover(): Promise<void> {
    if (rollingOver) return;
    rolloverError = '';
    rolloverMade = '';
    rollingOver = true;
    try {
      await undoRollover(sheetId);
      periods = await listPeriods(sheetId);
    } catch (e) {
      const title =
        e instanceof HttpError && e.body && typeof (e.body as { title?: unknown }).title === 'string'
          ? (e.body as { title: string }).title
          : '';
      rolloverError =
        e instanceof HttpError && (e.status === 403 || e.status === 409) && title
          ? title + '.'
          : 'Could not undo the rollover.';
    } finally {
      rollingOver = false;
    }
  }

  // The people import box: lines of name,grade,terms,contact each add a person, all or none.
  let importText = $state('');
  let importError = $state('');
  let importAdded = $state<number | null>(null);
  let importUpdated = $state<number | null>(null);
  let importing = $state(false);

  async function submitImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return; // a second submit before the first has answered
    importError = '';
    importAdded = null;
    importUpdated = null;
    if (importText.trim() === '') {
      importError = 'Paste at least one line of name,grade,terms,contact.';
      return;
    }
    importing = true;
    try {
      const done = await importPeople(sheetId, importText);
      for (const person of done.people) {
        const i = people.findIndex((p) => p.id === person.id);
        if (i >= 0) people[i] = person;
        else people.push(person);
      }
      importAdded = done.added;
      importUpdated = done.updated;
      importText = '';
    } catch (e) {
      importError =
        e instanceof HttpError && e.status === 409
          ? 'Nothing was imported: a name or contact is already in use, or a name, person or contact is given twice in the paste.'
          : e instanceof HttpError && e.status === 400
            ? 'Nothing was imported: check every line is name,grade,terms,contact (grade one of the sheet\'s grades, or blank for the default grade; terms a whole number of days or blank).'
            : 'Could not import these people.';
    } finally {
      importing = false;
    }
  }

  function resetForm(): void {
    editingId = null;
    name = '';
    grade = 'A';
    gradeFrom = '';
    terms = '';
    termsFrom = '';
    contact = '';
    tags = '';
    formError = '';
  }

  function openEditor(person: Person): void {
    delete personErrors[person.id];
    delete patronErrors[person.id];
    editingId = person.id;
    editingVersion = person.version;
    name = person.name;
    grade = gradeOn(person, session.today);
    gradeFrom = '';
    terms = person.terms === null ? '' : String(person.terms);
    editingTerms = terms;
    termsFrom = '';
    contact = person.contact ?? '';
    tags = (person.tags ?? []).join(', ');
    formError = '';
  }

  /** A refused save: nothing is stored; the form goes back to adding, showing why. */
  function refuse(message: string): void {
    if (editingId !== null) resetForm();
    formError = message;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    if (name.trim() === '') {
      refuse('A name is required.');
      return;
    }
    const from = gradeFrom.trim();
    if (from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      refuse('Type a from-date as YYYY-MM-DD.');
      return;
    }
    const days = String(terms ?? '').trim();
    if (days !== '' && !/^\d{1,4}$/.test(days)) {
      refuse('Terms are a whole number of days, 0 or more, or blank for none.');
      return;
    }
    const termsOn = termsFrom.trim();
    if (termsOn !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(termsOn)) {
      refuse('Type a terms from-date as YYYY-MM-DD.');
      return;
    }
    const keepTerms = editingId !== null && days === editingTerms && termsOn === '';
    const input = { name, grade, gradeFrom: from, ...(keepTerms ? {} : { terms: days, termsFrom: termsOn }), contact: contact.trim(), tags };
    saving = true;
    try {
      if (editingId === null) {
        const added = await addPerson(sheetId, input);
        people.push(added);
        addedHere[added.id] = true;
      } else {
        const saved = await updatePerson(sheetId, editingId, input, editingVersion);
        const i = people.findIndex((p) => p.id === saved.id);
        if (i >= 0) people[i] = saved;
      }
      resetForm();
    } catch (e) {
      if (e instanceof StaleEditError) {
        // someone else saved this person: show what is stored now, and keep the editor open on it
        const current = e.current;
        const i = people.findIndex((p) => p.id === current.id);
        if (i >= 0) people[i] = current;
        if (editingId === current.id) {
          editingVersion = current.version;
          name = current.name;
          grade = gradeOn(current, session.today);
          terms = current.terms === null ? '' : String(current.terms);
          contact = current.contact ?? '';
          tags = (current.tags ?? []).join(', ');
        }
        formError = 'Someone else has saved this person since you opened it; the form now shows their values.';
        return;
      }
      refuse(
        e instanceof HttpError && e.status === 409
          ? 'That name or contact is already in use on this sheet.'
          : editingId === null ? 'Could not add this person.' : 'Could not save this person.',
      );
    } finally {
      saving = false;
    }
  }
</script>

<Header {sheetId} peopleCount={people.length} {claims} dueTotal={dueTotal} overdueTotal={sheetOverdue.cents} mine={myFigures} myCrewTotal={myCrewTotal} {watchedDueTotal} gradeDue={gradeDueCents} settledTotal={splitTotal.settled} openTotal={splitTotal.open} {cutTotal} />
<Dashboard {sheetId} {claims} overdueCount={sheetOverdue.count} />

<Rates {sheetId} {rates} {inherited} today={session.today} onsaved={rateSaved} onwithdrawn={rateWithdrawn} />

<Periods {sheetId} {periods} dueTotal={(p) => formatCents(periodDueCents(p))} claimsCount={periodClaimsCount} onsaved={periodSaved} />

<Holidays {sheetId} onadded={holidayAdded} />
<VoidReasons {sheetId} reasons={voidReasons} onadded={(r) => voidReasons.push(r)} />

<Templates {sheetId} {templates} onsaved={templateSaved} />

{#key poolsVersion}
  <Pools {sheetId} {people} bind:pools />
  <Crews {sheetId} {people} dueTotal={crewDueTotal} bind:crews onchanged={reloadPools} />
{/key}

<section data-testid="people">
  <h3>People</h3>

  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each session.grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Grade from
      <input type="date" data-testid="person-form-grade-from" bind:value={gradeFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms (days)
      <input data-testid="person-form-terms" inputmode="numeric" bind:value={terms} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms from
      <input type="date" data-testid="person-form-terms-from" bind:value={termsFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" bind:value={contact} oninput={() => (formError = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" bind:value={tags} placeholder="comma separated" oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save person'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={resetForm}>Cancel</button>
    {/if}
    {#if formError}
      <p role="alert" data-testid="person-form-error">{formError}</p>
    {/if}
  </form>

  <form data-testid="quick-add" onsubmit={submitQuick}>
    <label>
      Name
      <input data-testid="quick-name" bind:value={quickName} oninput={() => (quickError = '')} />
    </label>
    <label>
      Amount
      <input data-testid="quick-amount" inputmode="decimal" bind:value={quickAmount} oninput={() => (quickError = '')} />
    </label>
    <button type="submit" data-testid="quick-submit" disabled={quickSaving}>Quick add claim</button>
    {#if quickError}
      <p role="alert" data-testid="quick-error">{quickError}</p>
    {/if}
  </form>

  <form data-testid="import-box" onsubmit={submitImport}>
    <label>
      Import people (name,grade,terms,contact per line; terms and contact may be left out; a name already on the sheet updates that person)
      <textarea data-testid="import-people" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-submit" disabled={importing}>Import people</button>
    {#if importAdded !== null}
      <span>Added <strong data-testid="import-added">{importAdded}</strong></span>
      <span>Updated <strong data-testid="import-updated">{importUpdated}</strong></span>
    {/if}
    {#if importError}
      <p role="alert" data-testid="import-error">{importError}</p>
    {/if}
  </form>

  <form data-testid="rollover-box" onsubmit={submitRollover}>
    <label>
      Roll over fiscal year
      <input data-testid="rollover-year" inputmode="numeric" placeholder="YYYY" bind:value={rolloverYearText}
        oninput={() => (rolloverError = '')} />
    </label>
    <button type="submit" data-testid="rollover" disabled={rollingOver}>Roll over</button>
    <button type="button" data-testid="rollover-undo" disabled={rollingOver} onclick={undoLastRollover}>
      Undo last rollover
    </button>
    {#if rolloverMade !== ''}
      <span>Periods made <strong data-testid="rollover-made">{rolloverMade}</strong></span>
    {/if}
    {#if rolloverError}
      <p role="alert" data-testid="rollover-error">{rolloverError}</p>
    {/if}
  </form>

  <form data-testid="opening-box" onsubmit={submitOpenings}>
    <label>
      Paste opening balances (name,period,amount per line)
      <textarea data-testid="opening-import" rows="3" bind:value={openingText} oninput={() => (openingError = '')}></textarea>
    </label>
    <button type="submit" data-testid="opening-import-submit" disabled={openingBusy}>Add opening balances</button>
    {#if openingAdded !== null}
      <span>Lines through <strong data-testid="opening-import-done">{openingAdded}</strong></span>
    {/if}
    {#if openingError}
      <p role="alert" data-testid="opening-error">{openingError}</p>
    {/if}
  </form>

  <form data-testid="paste-box" onsubmit={submitPaste}>
    <label>
      Paste claims (name,amount,date,note per line; end the note with " #reference" to give one)
      <textarea data-testid="paste-claims" rows="4" bind:value={pasteText} oninput={() => (pasteError = '')}></textarea>
    </label>
    <button type="submit" data-testid="paste-submit" disabled={pasting}>Add and open pasted claims</button>
    {#if pasteAdded !== null}
      <span>Lines through <strong data-testid="paste-added">{pasteAdded}</strong></span>
    {/if}
    {#if pasteError}
      <p role="alert" data-testid="paste-error">{pasteError}</p>
    {/if}
  </form>

  <div data-testid="bulk-open-bar">
    <button type="button" data-testid="bulk-open" disabled={bulkOpening} onclick={bulkOpen}>Open selected claims</button>
    {#if bulkOpenResult}
      <span>Opened <strong data-testid="bulk-opened">{bulkOpenResult.opened}</strong>,
        refused <strong data-testid="bulk-refused">{bulkOpenResult.refused}</strong></span>
    {/if}
    {#if bulkOpenError}
      <p role="alert" data-testid="bulk-open-error">{bulkOpenError}</p>
    {/if}
  </div>

  <div data-testid="bulk-settle-bar">
    <button type="button" data-testid="bulk-settle" disabled={bulkSettling} onclick={bulkSettle}>Settle selected claims</button>
    <span>Last batch <strong data-testid="bulk-settle-batch">{session.lastBatch > 0 ? session.lastBatch : ''}</strong></span>
    {#if bulkSettleResult}
      <span>Settled <strong data-testid="bulk-settled">{bulkSettleResult.settled}</strong>,
        refused <strong data-testid="bulk-settle-refused">{bulkSettleResult.refused}</strong></span>
    {/if}
    {#if bulkSettleError}
      <p role="alert" data-testid="bulk-settle-error">{bulkSettleError}</p>
    {/if}
  </div>

  <div data-testid="bulk-reassign-bar">
    <label>
      Move selected claims to
      <select data-testid="bulk-reassign-to" bind:value={bulkReassignTo} onchange={() => (bulkReassignError = '')}>
        <option value="">Choose a person…</option>
        {#each people as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="button" data-testid="bulk-reassign" disabled={bulkReassigning} onclick={bulkReassign}>Move selected claims</button>
    {#if bulkReassignResult}
      <span>Moved <strong data-testid="bulk-reassigned">{bulkReassignResult.reassigned}</strong>,
        refused <strong data-testid="bulk-reassign-refused">{bulkReassignResult.refused}</strong></span>
    {/if}
    {#if bulkReassignError}
      <p role="alert" data-testid="bulk-reassign-error">{bulkReassignError}</p>
    {/if}
  </div>

  <div data-testid="bulk-redate-bar">
    <label>
      Re-date selected claims to
      <input type="date" data-testid="bulk-redate-date" bind:value={bulkRedateDate}
        oninput={() => (bulkRedateError = '')} />
    </label>
    <button type="button" data-testid="bulk-redate" disabled={bulkRedating} onclick={bulkRedate}>Re-date selected claims</button>
    {#if bulkRedateResult}
      <span>Re-dated <strong data-testid="bulk-redated">{bulkRedateResult.redated}</strong>,
        refused <strong data-testid="bulk-redate-refused">{bulkRedateResult.refused}</strong></span>
    {/if}
    {#if bulkRedateError}
      <p role="alert" data-testid="bulk-redate-error">{bulkRedateError}</p>
    {/if}
  </div>

  <div data-testid="bulk-void-bar">
    {#if voidReasons.length > 0}
      <label>
        Void reason
        <select data-testid="bulk-void-reason" bind:value={bulkVoidReason} onchange={() => (bulkVoidError = '')}>
          <option value="">Choose a reason…</option>
          {#each voidReasons as r (r.reason)}
            <option value={r.reason}>{r.reason}</option>
          {/each}
        </select>
      </label>
    {/if}
    <button type="button" data-testid="bulk-void" disabled={bulkVoiding} onclick={bulkVoid}>Void selected claims</button>
    {#if bulkVoidResult}
      <span>Voided <strong data-testid="bulk-voided">{bulkVoidResult.voided}</strong>,
        refused <strong data-testid="bulk-void-refused">{bulkVoidResult.refused}</strong></span>
    {/if}
    {#if bulkVoidError}
      <p role="alert" data-testid="bulk-void-error">{bulkVoidError}</p>
    {/if}
  </div>

  <div data-testid="bulk-grade-bar">
    <label>
      Grade selected people
      <select data-testid="bulk-grade" bind:value={bulkGradeChoice} onchange={() => (bulkGradeError = '')}>
        {#each session.grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      From
      <input type="date" data-testid="bulk-grade-from" bind:value={bulkGradeFrom} oninput={() => (bulkGradeError = '')} />
    </label>
    <button type="button" data-testid="bulk-grade-apply" disabled={bulkGrading} onclick={bulkGrade}>Grade selected</button>
    {#if bulkGraded !== null}
      <span>Changed <strong data-testid="bulk-graded">{bulkGraded}</strong></span>
    {/if}
    {#if bulkGradeError}
      <p role="alert" data-testid="person-error">{bulkGradeError}</p>
    {/if}
  </div>

  <div data-testid="bulk-retire-bar">
    <label>
      Retire selected people from
      <input type="date" data-testid="bulk-retire-date" bind:value={bulkRetireFrom} oninput={() => (bulkRetireError = '')} />
    </label>
    <button type="button" data-testid="bulk-retire" disabled={bulkRetiring} onclick={bulkRetire}>Retire selected</button>
    {#if bulkRetired !== null}
      <span>Retired <strong data-testid="bulk-retired">{bulkRetired}</strong></span>
    {/if}
    {#if bulkRetireError}
      <p role="alert" data-testid="person-error">{bulkRetireError}</p>
    {/if}
  </div>

  <div data-testid="bulk-hold-bar">
    <label>
      Hold selected people from
      <input type="date" data-testid="bulk-hold-from" bind:value={bulkHoldFrom} oninput={() => (bulkHoldError = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="bulk-hold-to" bind:value={bulkHoldTo} oninput={() => (bulkHoldError = '')} />
    </label>
    <button type="button" data-testid="bulk-hold" disabled={bulkHolding} onclick={bulkHold}>Hold selected</button>
    {#if bulkHeld !== null}
      <span>Held <strong data-testid="bulk-held">{bulkHeld}</strong></span>
    {/if}
    {#if bulkHoldError}
      <p role="alert" data-testid="person-error">{bulkHoldError}</p>
    {/if}
  </div>

  <div data-testid="plan-generate-bar">
    <button type="button" data-testid="plan-generate" disabled={generating} onclick={generate}>Generate plans' claims</button>
    {#if planGenerated !== null}
      <span>Made <strong data-testid="plan-generated-count">{planGenerated}</strong></span>
    {/if}
    {#if planGenerateError}
      <p role="alert" data-testid="plan-generate-error">{planGenerateError}</p>
    {/if}
  </div>

  <div data-testid="snapshot-bar">
    <input type="date" data-testid="snapshot-from" bind:value={snapshotFrom} aria-label="Snapshot from" />
    <input type="date" data-testid="snapshot-to" bind:value={snapshotTo} aria-label="Snapshot to" />
    <button type="button" data-testid="snapshot-compare" onclick={compareSnapshots}>Compare snapshots</button>
    {#if snapshotLines !== null}
      {#each snapshotLines as line, i (i)}
        <div data-testid="snapshot-line">{line}</div>
      {/each}
    {/if}
  </div>

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export people (CSV)</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims (CSV)</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods (CSV)</button>
  <button type="button" data-testid="export-tree" onclick={exportTree}>Export tree people (CSV)</button>
  <button type="button" data-testid="export-policy" onclick={exportPolicy}>Export policy versions (CSV)</button>

  {#if listError}
    <p role="alert" data-testid="people-error">{listError}</p>
  {:else if people.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead>
        <tr><th></th><th>Name</th><th>Grade</th><th>Active</th>{#if shows('terms')}<th>Terms</th>{/if}{#if shows('contact')}<th>Contact</th>{/if}<th>Tags</th>{#if shows('claimed')}<th>Claimed</th>{/if}<th>Due</th><th>By period</th><th>Overdue</th><th>Aged due</th><th>Statements</th><th>Retired</th><th>Hold</th><th>Patrons</th><th>Watched</th><th></th><th>Plans</th><th>Claims</th></tr>
      </thead>
      <tbody>
        {#each sortedListed as person (person.id)}
          {@const personOverdue = overdueOf(claimsByPerson.get(person.id) ?? [])}
          {@const aged = agedCents(person)}
          {@const split = splitCents(person)}
          {@const byStatus = countByStatus(claimsByPerson.get(person.id) ?? [])}
          <tr data-testid="person-row-{person.id}">
            <td>
              <input type="checkbox" data-testid="person-select" aria-label="Select {person.name}"
                checked={selectedPeople[person.id] === true}
                onchange={(e) => selectPerson(person.id, e.currentTarget.checked)} />
            </td>
            <td>
              <span data-testid="person-name">{nameWithGrade(person, session.today)}</span>
              <button type="button" data-testid="person-move-up" aria-label="Move {person.name} up"
                disabled={moving === person.id} onclick={() => move(person, 'up')}>↑</button>
              <button type="button" data-testid="person-move-down" aria-label="Move {person.name} down"
                disabled={moving === person.id} onclick={() => move(person, 'down')}>↓</button>
              {#if shows('aliases')}aka <span data-testid="person-aliases">{(person.aliases ?? []).join(', ')}</span>{/if}
              clashing <span data-testid="person-clashing">{person.clashing ? 'yes' : 'no'}</span>
              from <span data-testid="person-origin">{person.origin ?? ''}</span>
              <input data-testid="person-alias-input" aria-label="Alias of {person.name}"
                bind:value={aliasInputs[person.id]} oninput={() => delete personErrors[person.id]} />
              <button type="button" data-testid="person-alias-add" disabled={aliasing === person.id}
                onclick={() => submitAlias(person)}>Add alias</button>
            </td>
            <td>
              <span data-testid="person-grade">{gradeOn(person, session.today)}</span>
              <select data-testid="person-inline-grade" aria-label="Grade of {person.name}"
                value={inlineGrades[person.id] ?? gradeOn(person, session.today)}
                onchange={(e) => {
                  inlineGrades[person.id] = e.currentTarget.value as Grade;
                  delete personErrors[person.id];
                }}>
                {#each session.grades as g (g)}
                  <option value={g}>{g}</option>
                {/each}
              </select>
              <button type="button" data-testid="person-inline-grade-save" disabled={inlineGrading === person.id}
                onclick={() => saveInlineGrade(person)}>Save grade</button>
            </td>
            <td data-testid="person-active">{isActive(person) ? 'yes' : 'no'}</td>
            {#if shows('terms')}<td data-testid="person-terms">{person.terms ?? ''}</td>{/if}
            {#if shows('contact')}<td data-testid="person-contact">{person.contact ?? ''}</td>{/if}
            <td data-testid="person-tags">{(person.tags ?? []).join(', ')}</td>
            {#if shows('claimed')}<td data-testid="person-claimed">{fig(formatCents(claimedCents(person.id)))}</td>{/if}
            <td>
              {#if shows('due-total')}<span data-testid="person-due-total">{fig(formatDue(personDueCents(person)))}</span>{/if}
              {#if shows('excess')}excess <span data-testid="person-excess">{fig(formatCents(excessCents(person)))}</span>{/if}
              settled <span data-testid="person-settled-total">{fig(formatCents(split.settled))}</span>
              open <span data-testid="person-open-total">{fig(formatCents(split.open))}</span>
              claims open <span data-testid="person-claims-OPEN-count">{byStatus.get('OPEN') ?? 0}</span>
              settled <span data-testid="person-claims-SETTLED-count">{byStatus.get('SETTLED') ?? 0}</span>
              cut <span data-testid="person-cut-total">{fig(formatCents(cutCentsById.get(person.id) ?? 0))}</span>
              score <span data-testid="person-score">{String(scoreOf(split.scored, personOverdue.count) || 0)}</span>
              band <span data-testid="person-band">{bandOf(scoreOf(split.scored, personOverdue.count) || 0)}</span>
            </td>
            <td>
              {#each sortedPeriods as period (period.id)}
                <span>{period.name} <span data-testid="person-period-{period.name}-due-total">{fig(formatCents(personPeriodDueCents(person, period)))}</span> carried <span data-testid="person-period-{period.name}-carried">{fig(formatCents(personPeriodCarriedCents(person, period)))}</span></span>
              {/each}
            </td>
            <td>
              {#if shows('overdue-count')}<span data-testid="person-overdue-count">{personOverdue.count}</span> overdue{/if}
              {#if shows('overdue-total')}total <span data-testid="person-overdue-total">{fig(formatCents(personOverdue.cents))}</span>{/if}
            </td>
            <td>
              0–30 <span data-testid="person-aged-0-30">{fig(formatCents(aged.upTo30))}</span>
              31–60 <span data-testid="person-aged-31-60">{fig(formatCents(aged.upTo60))}</span>
              61+ <span data-testid="person-aged-61">{fig(formatCents(aged.over60))}</span>
            </td>
            <td>
              {#if shows('statement-count')}<span data-testid="person-statement-count">{person.statementCount}</span>{/if}
              {#if shows('stated-total')}last <span data-testid="person-stated-total">{fig(person.statementCount > 0 ? (person.statedTotal ?? 'n/a') : '')}</span>{/if}
              {#if shows('statement-date')}on <span data-testid="person-statement-date">{person.statementDate ?? ''}</span>{/if}
              <input type="date" data-testid="person-statement-asof" aria-label="Statement as of"
                bind:value={statementAsOfs[person.id]} oninput={() => delete personErrors[person.id]} />
              <button type="button" data-testid="person-statement" disabled={stating === person.id}
                onclick={() => statement(person)}>Statement</button>
              <button type="button" data-testid="person-unstate" disabled={unstating === person.id}
                onclick={() => unstate(person)}>Cancel statement</button>
              <button type="button" data-testid="person-export-statement"
                onclick={() => exportStatement(person)}>Export statement</button>
              <button type="button" data-testid="person-export"
                onclick={() => exportPerson(person)}>Export row</button>
              {#if personErrors[person.id]}
                <p role="alert" data-testid="person-error">{personErrors[person.id]}</p>
              {/if}
            </td>
            <td>
              {#if shows('retired')}<span data-testid="person-retired">{person.retiredFrom !== null ? 'yes' : 'no'}</span>{/if}
              from <span data-testid="person-retired-from">{person.retiredFrom ?? ''}</span>
              <input type="date" data-testid="person-retire-date" bind:value={retireDates[person.id]}
                oninput={() => delete personErrors[person.id]} />
              <button type="button" data-testid="person-retire" disabled={retiring === person.id}
                onclick={() => retire(person)}>Retire</button>
              <button type="button" data-testid="person-unretire" disabled={unretiring === person.id}
                onclick={() => unretire(person)}>Unretire</button>
              flagged <span data-testid="person-flag-shown">{flagShown(person)}</span>
              <input type="text" data-testid="person-flag-reason" aria-label="Flag reason for {person.name}"
                bind:value={flagReasons[person.id]} oninput={() => delete personErrors[person.id]} />
              <input type="date" data-testid="person-flag-until" aria-label="Flag until"
                bind:value={flagUntils[person.id]} oninput={() => delete personErrors[person.id]} />
              <button type="button" data-testid="person-flag" disabled={flagging === person.id}
                onclick={() => flag(person)}>Flag</button>
              approver <span data-testid="person-approver">{person.approver ?? ''}</span>
              <input type="text" data-testid="person-approver-input" aria-label="Approver for {person.name}"
                bind:value={approverInputs[person.id]} oninput={() => delete personErrors[person.id]} />
              <button type="button" data-testid="person-approver-save" disabled={savingApprover === person.id}
                onclick={() => saveApprover(person)}>Set approver</button>
              {#each person.retirements as past, i (i)}
                <div data-testid="person-retirement-line">{past.from} to {past.to}</div>
              {/each}
              {#each timelineOf(person) as line, i (i)}
                <div data-testid="person-timeline-line">{line}</div>
              {/each}
              {#each person.snapshots as line, i (i)}
                <div data-testid="person-snapshot-line">{line}</div>
              {/each}
              {#each person.statementLines as line, i (i)}
                <div data-testid="person-statement-line-line">{line}</div>
              {/each}
              <select data-testid="person-merge-into" aria-label="Merge {person.name} into"
                bind:value={mergeChoice[person.id]} onchange={() => delete personErrors[person.id]}>
                <option value="">Merge into…</option>
                {#each people as other (other.id)}
                  <option value={String(other.id)}>{other.name}</option>
                {/each}
              </select>
              <button type="button" data-testid="person-merge" disabled={merging === person.id}
                onclick={() => merge(person)}>Merge</button>
              <button type="button" data-testid="person-merge-undo" disabled={merging === person.id}
                onclick={() => mergeUndo(person)}>Undo merge</button>
              <input type="text" data-testid="person-transfer-to" aria-label="Transfer {person.name} to sheet"
                placeholder="Sheet id" bind:value={transferTo[person.id]}
                oninput={() => delete personErrors[person.id]} />
              <button type="button" data-testid="person-transfer" disabled={transferring === person.id}
                onclick={() => transfer(person)}>Transfer</button>
              <button type="button" data-testid="person-transfer-undo" disabled={transferring === person.id}
                onclick={() => transferUndo(person)}>Undo transfer</button>
            </td>
            <td>
              {#if shows('hold')}<span data-testid="person-hold">{person.held ? 'yes' : 'no'}</span>{/if}
              <ul>
                {#each person.holds ?? [] as h, i (i)}
                  <li data-testid="person-hold-line">{h.from} to {h.to ?? '…'}</li>
                {/each}
              </ul>
              <input type="date" data-testid="person-hold-from" aria-label="Hold from"
                bind:value={holdFroms[person.id]} oninput={() => delete personErrors[person.id]} />
              <input type="date" data-testid="person-hold-to" aria-label="Hold to"
                bind:value={holdTos[person.id]} oninput={() => delete personErrors[person.id]} />
              <button type="button" data-testid="person-hold-toggle" disabled={holding === person.id}
                onclick={() => addHold(person)}>Hold</button>
            </td>
            <td>
              {#if shows('patrons')}<span data-testid="person-patrons">{patronNames(person.id)}</span>{/if}
              {#if shows('backing')}backing <span data-testid="person-backing">{fig(formatCents(backingCents(person.id)))}</span>{/if}
              <select data-testid="person-patron-select" bind:value={patronChoice[person.id]}
                onchange={() => delete patronErrors[person.id]}>
                <option value="">Choose…</option>
                {#each people as other (other.id)}
                  <option value={String(other.id)}>{other.name}</option>
                {/each}
              </select>
              <button type="button" data-testid="person-patron-add" disabled={addingPatron === person.id}
                onclick={() => submitPatron(person)}>Add patron</button>
              {#if patronErrors[person.id]}
                <p role="alert" data-testid="person-patron-error">{patronErrors[person.id]}</p>
              {/if}
            </td>
            <td>
              <span data-testid="person-watched">{watched[person.id] ? 'yes' : 'no'}</span>
              <button type="button" data-testid="person-watch" disabled={watching === person.id}
                onclick={() => toggleWatch(person)}>{watched[person.id] ? 'Unwatch' : 'Watch'}</button>
            </td>
            <td>
              <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>
                Edit
              </button>
            </td>
            <td>
              <PersonPlans {sheetId} personId={person.id} plans={plansByPerson.get(person.id) ?? []}
                onadded={(plan) => plans.push(plan)} onplans={(all) => (plans = all)} onamount={planAmountChanged} />
            </td>
            <td>
              <PersonClaims
                {sheetId}
                personId={person.id}
                claims={claimsByPerson.get(person.id) ?? []}
                due={(claim) => formatDue(claimDueCents(claim, person))}
                period={(claim) => periodOn(periods, claim.dueBy)?.name ?? ''}
                {capped}
                {dueBy}
                {overdue}
                closedOn={(date) => periodOn(periods, date)?.closed === true}
                retiredFrom={person.retiredFrom}
                retirements={person.retirements}
                onsaved={claimSaved}
                others={people.filter((p) => p.id !== person.id).map((p) => ({ id: p.id, name: p.name }))}
                everyone={people.map((p) => ({ id: p.id, name: p.name }))}
                selected={selectedClaims}
                onselect={selectClaim}
                {refTaken}
                voidReasons={voidReasons.map((r) => r.reason)}
                templates={templates.map((t) => t.name)}
                onvoided={claimVoided}
                {comments}
                oncommented={claimCommented}
              />
            </td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}

  <p>Claimed total <strong data-testid="rollup-claimed-total">{fig(formatCents(claimedTotal))}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{fig(formatCents(dueTotal))}</strong></p>
  <p>
    Settled total <strong data-testid="rollup-settled-total">{fig(formatCents(splitTotal.settled))}</strong>,
    open total <strong data-testid="rollup-open-total">{fig(formatCents(splitTotal.open))}</strong>
  </p>
  <p>Cut total <strong data-testid="rollup-cut-total">{fig(formatCents(cutTotal))}</strong></p>
  <p>
    Due by age: 0–30 <strong data-testid="rollup-aged-0-30">{fig(formatCents(agedTotal.upTo30))}</strong>,
    31–60 <strong data-testid="rollup-aged-31-60">{fig(formatCents(agedTotal.upTo60))}</strong>,
    61+ <strong data-testid="rollup-aged-61">{fig(formatCents(agedTotal.over60))}</strong>
  </p>
  <p>
    Overdue <strong data-testid="rollup-overdue-count">{sheetOverdue.count}</strong>
    totalling <strong data-testid="rollup-overdue-total">{fig(formatCents(sheetOverdue.cents))}</strong>
  </p>
  {#if monthDue.size > 0}
    <table data-testid="month-totals">
      <thead><tr><th>Month</th><th>Due</th></tr></thead>
      <tbody>
        {#each [...monthDue] as [month, cents] (month)}
          <tr>
            <td>{month}</td>
            <td data-testid="month-{month}-due-total">{fig(formatCents(cents))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  {#if sheetTags.length > 0}
    <table data-testid="tag-totals">
      <thead><tr><th>Tag</th><th>Due</th></tr></thead>
      <tbody>
        {#each sheetTags as tag (tag)}
          <tr>
            <td>{tag}</td>
            <td data-testid="tag-{tag}-due-total">{fig(formatCents(tagDue.get(tag) ?? 0))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>

<Summary {people} {claims} {periods} {voidReasons} today={session.today} personDue={personDueCents} personActive={isActive} periodDue={periodDueCents} classicPeriodDue={classicPeriodDueCents} {classicDueTotal} />
