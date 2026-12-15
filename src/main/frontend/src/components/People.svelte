<script lang="ts">
  import { fig } from '../locale.svelte';
  import { downloadCsv } from '../csv';
  import { HttpError, getJson } from '../api/http';
  import { people, peopleView, isRetired, addPerson, updatePerson, takeStatement, cancelStatement, retirePerson, unretirePerson, movePerson, addHold, flagPerson, setApprover, addPatron, addAlias, mergePerson, undoMerge, transferPerson, undoTransfer, isWatched, personSelection, togglePersonSelected, bulkGradePeople, bulkRetirePeople, bulkHoldPeople, gradePerson, setWatched, StaleEdit, timeline as timelineOf, PEOPLE_SORTS, nameKey, type Grade, type Person } from '../people.svelte';
  import { sheetGrades } from '../grades.svelte';
  import { COLUMNS, shown, setShown } from '../columns.svelte';
  import { claims, claimSelection, bulkOpenClaims, bulkSettleClaims, bulkReassignClaims, bulkRedateClaims, bulkVoidClaims, claimedCents, claimsOf, cents, countsClaimed, money } from '../claims.svelte';
  import { addDays, claimDueCents, dueText } from '../rates.svelte';
  import { session, shownToday } from '../session.svelte';
  import { voidReasons } from '../voidReasons.svelte';
  import { periods, periodOf } from '../periods.svelte';
  import { refreshPools, personCutTotal, sheetCutTotal } from '../pools.svelte';
  import { refreshCrews, crewmateIds } from '../crews.svelte';
  import { roles } from '../roles.svelte';
  import { scoreBand } from '../settings.svelte';
  import { gradeNow, shownName, isActive, personPeriodCarriedCents, personPeriodDueCents, personDueCents, personExcessCents, personOverdue, personAged, personSplit, personStatusCount, personScore, sheetAged, sheetDueCents, sheetOverdue, sheetSplit } from '../figures.svelte';
  import PersonClaims from './PersonClaims.svelte';
  import PersonPlans from './PersonPlans.svelte';
  import PlanGenerate from './PlanGenerate.svelte';
  import QuickAdd from './QuickAdd.svelte';
  import PasteClaims from './PasteClaims.svelte';
  import ImportOpenings from './ImportOpenings.svelte';
  import ImportPeople from './ImportPeople.svelte';

  let { sheet }: { sheet: string } = $props();

  let editingId = $state<number | null>(null);
  /** The version of the person the editor loaded. */
  let editingVersion = $state(0);
  let name = $state('');
  let grade = $state<Grade>('A');
  /** The date the form's grade applies from; blank takes the sheet's today. */
  let gradeFrom = $state('');
  /** The person's own terms in days; blank for none. */
  let terms = $state('');
  /** The date the form's terms apply from; blank for the beginning of time. */
  let termsFrom = $state('');
  /** The person's contact; blank for none. */
  let contact = $state('');
  /** The person's tags, comma separated; blank for none. */
  let tags = $state('');
  let error = $state('');
  let saving = $state(false);
  /** A refused row action, per person id; cleared by the next action on that row. */
  let personErrors = $state<Record<number, string>>({});

  /** The as-of date typed on each row's statement (blank: the statement is taken now). */
  let statementAsOfs = $state<Record<number, string>>({});

  async function statement(p: Person): Promise<void> {
    delete personErrors[p.id];
    const asOf = (statementAsOfs[p.id] ?? '').trim();
    // the typed date is used once: it never carries into the next statement, refused or not
    statementAsOfs[p.id] = '';
    try {
      await takeStatement(sheet, p.id, asOf);
    } catch {
      personErrors[p.id] = 'Could not take that statement.';
    }
  }

  async function unstate(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await cancelStatement(sheet, p.id);
    } catch {
      personErrors[p.id] = 'Could not cancel that statement.';
    }
  }

  async function watch(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await setWatched(sheet, p.id, !isWatched(p));
    } catch {
      personErrors[p.id] = 'Could not change watching that person.';
    }
  }

  /** The hold from- and to-dates typed on each row (blank: the sheet's today; no end). */
  let holdFroms = $state<Record<number, string>>({});
  let holdTos = $state<Record<number, string>>({});

  async function hold(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await addHold(sheet, p.id, (holdFroms[p.id] ?? '').trim(), (holdTos[p.id] ?? '').trim());
      delete holdFroms[p.id];
      delete holdTos[p.id];
    } catch {
      personErrors[p.id] = 'Could not hold that person.';
    }
  }

  /** The flag reason and until-date typed on each row (blank until: the sheet's today). */
  let flagReasons = $state<Record<number, string>>({});
  let flagUntils = $state<Record<number, string>>({});

  async function flag(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await flagPerson(sheet, p.id, (flagReasons[p.id] ?? '').trim(), (flagUntils[p.id] ?? '').trim());
      delete flagReasons[p.id];
      delete flagUntils[p.id];
    } catch {
      personErrors[p.id] = 'Could not flag that person.';
    }
  }

  /** The approver typed on each row. */
  let approverInputs = $state<Record<number, string>>({});

  async function saveApprover(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await setApprover(sheet, p.id, (approverInputs[p.id] ?? '').trim());
      delete approverInputs[p.id];
    } catch {
      personErrors[p.id] = 'Could not set that approver.';
    }
  }

  /** The patron picked on each row (a person id), and a refused patron add per person id. */
  let patronPicks = $state<Record<number, string>>({});
  let patronErrors = $state<Record<number, string>>({});

  /** The people a person may still name as a patron: everyone else not already their patron. */
  const patronChoices = (p: Person): Person[] =>
    people.list.filter((x) => x.id !== p.id && !p.patronIds.includes(x.id));

  const byName = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);
  /** a / b (b > 0) rounded half to even to a whole number. */
  const divHalfEven = (a: number, b: number): number => {
    const q = Math.floor(a / b);
    const r = a - q * b;
    if (2 * r > b) return q + 1;
    if (2 * r < b) return q;
    return q % 2 === 0 ? q : q + 1;
  };
  /** A person's patrons in the order named, each with their share in hundredths of a percent:
   *  100.00 split equally, each share rounded half to even, the remainder to the first-named. */
  const patronShares = (p: Person): { patron: Person; share: number }[] => {
    const patrons = p.patronIds
      .map((id) => people.list.find((x) => x.id === id))
      .filter((x): x is Person => x !== undefined);
    if (patrons.length === 0) return [];
    const each = divHalfEven(10000, patrons.length);
    const rest = 10000 - each * patrons.length;
    return patrons.map((patron, i) => ({ patron, share: i === 0 ? each + rest : each }));
  };
  /** A person's patrons as "<name> <share>", sorted by name. */
  const patronNames = (p: Person): string[] =>
    patronShares(p)
      .sort((a, b) => byName(a.patron.name, b.patron.name))
      .map(({ patron, share }) => `${shownName(patron)} ${money(share)}`);
  /** A person's backing: over their patrons, the figures of the patron's SETTLED claims dated within
   *  the 90 days up to and including the sheet's today (each at its frozen figure) times the patron's
   *  share over 100, added up and rounded half to even (0 with none). */
  const backing = (p: Person): number => {
    const today = shownToday();
    if (today === null) return 0;
    const from = addDays(today, -89);
    const total = patronShares(p).reduce((sum, { patron, share }) => {
      const figure = claimsOf(patron.id)
        .filter((c) => c.status === 'SETTLED' && from <= c.date && c.date <= today)
        .reduce((s, c) => s + (claimDueCents(c, patron.grades) ?? 0), 0);
      return sum + figure * share;
    }, 0);
    return divHalfEven(total, 10000);
  };

  /** The alias typed on each row. */
  let aliasInputs = $state<Record<number, string>>({});

  async function alias(p: Person): Promise<void> {
    delete personErrors[p.id];
    const typed = (aliasInputs[p.id] ?? '').trim();
    if (!typed) {
      personErrors[p.id] = 'Type an alias.';
      return;
    }
    try {
      await addAlias(sheet, p.id, typed);
      delete aliasInputs[p.id];
    } catch {
      personErrors[p.id] = 'That alias is already a name or alias on this sheet.';
    }
  }

  /** The person picked on each row to merge it into (a person id). */
  let mergePicks = $state<Record<number, string>>({});

  async function merge(p: Person): Promise<void> {
    delete personErrors[p.id];
    const into = Number(mergePicks[p.id] ?? '');
    if (!into || into === p.id) {
      personErrors[p.id] = 'Pick another person to merge into.';
      return;
    }
    try {
      await mergePerson(sheet, p.id, into);
      await refreshPools(sheet);
      await refreshCrews(sheet);
      delete mergePicks[p.id];
    } catch {
      personErrors[p.id] = 'Could not merge that person.';
    }
  }

  async function mergeUndo(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await undoMerge(sheet, p.id);
      await refreshPools(sheet);
      await refreshCrews(sheet);
    } catch {
      personErrors[p.id] = 'Could not undo a merge: only the steward who made the last merge into this person can, on the same day.';
    }
  }

  /** The sheet id typed on each row to transfer the person to. */
  let transferTargets = $state<Record<number, string>>({});

  async function transfer(p: Person): Promise<void> {
    delete personErrors[p.id];
    const to = (transferTargets[p.id] ?? '').trim();
    if (!to || to === sheet) {
      personErrors[p.id] = 'Enter another sheet id to transfer to.';
      return;
    }
    try {
      await transferPerson(sheet, p.id, to);
      await refreshPools(sheet);
      await refreshCrews(sheet);
      delete transferTargets[p.id];
    } catch {
      personErrors[p.id] = 'Could not transfer that person.';
    }
  }

  async function transferUndo(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await undoTransfer(sheet, p.id);
      await refreshPools(sheet);
      await refreshCrews(sheet);
    } catch {
      personErrors[p.id] = 'Could not undo that transfer.';
    }
  }

  async function patron(p: Person): Promise<void> {
    delete patronErrors[p.id];
    const pick = Number(patronPicks[p.id] ?? '');
    if (!pick || pick === p.id || p.patronIds.includes(pick)) {
      patronErrors[p.id] = 'Pick another person who is not already a patron.';
      return;
    }
    try {
      await addPatron(sheet, p.id, pick);
      delete patronPicks[p.id];
    } catch {
      patronErrors[p.id] = 'Could not add that patron.';
    }
  }

  /** Move the person up or down the list, swapping them with their neighbour. */
  async function move(p: Person, direction: 'up' | 'down'): Promise<void> {
    delete personErrors[p.id];
    try {
      await movePerson(sheet, p.id, direction);
    } catch {
      personErrors[p.id] = direction === 'up'
        ? 'The first person in the list cannot move up.'
        : 'The last person in the list cannot move down.';
    }
  }

  /** The retire-from date typed on each row (blank: the sheet's today). */
  let retireDates = $state<Record<number, string>>({});

  let inlineGrades = $state<Record<number, Grade>>({});

  async function inlineGrade(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await gradePerson(sheet, p.id, inlineGrades[p.id] ?? gradeNow(p));
      delete inlineGrades[p.id];
    } catch {
      personErrors[p.id] = 'Could not change that person\'s grade.';
    }
  }

  async function retire(p: Person): Promise<void> {
    delete personErrors[p.id];
    const date = (retireDates[p.id] ?? '').trim();
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      personErrors[p.id] = 'A retirement date is yyyy-mm-dd, or blank for the sheet\'s today.';
      return;
    }
    try {
      await retirePerson(sheet, p.id, date);
      delete retireDates[p.id];
    } catch {
      personErrors[p.id] = 'Could not retire that person.';
    }
  }

  async function unretire(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await unretirePerson(sheet, p.id);
    } catch {
      personErrors[p.id] = 'Only a retired person can be unretired.';
    }
  }

  /** The people listed: everyone, or only those not retired unless retired people are shown.
   *  Totals always count everyone. */
  /** The last bulk open's result; gone while a bulk open runs. */
  let bulkResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkError = $state('');
  let bulkRunning = $state(false);

  async function bulkOpen(): Promise<void> {
    if (bulkRunning) return;
    bulkResult = null;
    bulkError = '';
    if (claimSelection.ids.length === 0) {
      bulkError = 'Select the claims to open.';
      return;
    }
    bulkRunning = true;
    try {
      bulkResult = await bulkOpenClaims(sheet, claimSelection.ids);
      claimSelection.ids = [];
    } catch {
      bulkError = 'Could not open those claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The last bulk settle's result; gone while a bulk settle runs. */
  let settleResult = $state<{ settled: number; refused: number } | null>(null);
  let settleError = $state('');

  async function bulkSettle(): Promise<void> {
    if (bulkRunning) return;
    settleResult = null;
    settleError = '';
    if (claimSelection.ids.length === 0) {
      settleError = 'Select the claims to settle.';
      return;
    }
    bulkRunning = true;
    try {
      settleResult = await bulkSettleClaims(sheet, claimSelection.ids);
      claimSelection.ids = [];
    } catch {
      settleError = 'Could not settle those claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The bulk move form, and its last result; gone while a bulk move runs. */
  let reassignTo = $state('');
  let reassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let reassignError = $state('');

  async function bulkReassign(): Promise<void> {
    if (bulkRunning) return;
    reassignResult = null;
    reassignError = '';
    if (claimSelection.ids.length === 0) {
      reassignError = 'Select the claims to move.';
      return;
    }
    const to = Number(reassignTo);
    if (!to) {
      reassignError = 'Pick the person to move the claims to.';
      return;
    }
    bulkRunning = true;
    try {
      reassignResult = await bulkReassignClaims(sheet, claimSelection.ids, to);
      claimSelection.ids = [];
    } catch {
      reassignError = 'Could not move those claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The bulk re-date form, and its last result; gone while a bulk re-date runs. */
  let redateTo = $state('');
  let redateResult = $state<{ redated: number; refused: number } | null>(null);
  let redateError = $state('');

  async function bulkRedate(): Promise<void> {
    if (bulkRunning) return;
    redateResult = null;
    redateError = '';
    if (claimSelection.ids.length === 0) {
      redateError = 'Select the claims to re-date.';
      return;
    }
    const to = redateTo.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(to)) {
      redateError = 'Give the new date of the claims, yyyy-mm-dd.';
      return;
    }
    bulkRunning = true;
    try {
      redateResult = await bulkRedateClaims(sheet, claimSelection.ids, to);
      claimSelection.ids = [];
    } catch {
      redateError = 'Could not re-date those claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The bulk void form (its reason, while the sheet has void reasons), and its last result; gone while a bulk void runs. */
  let voidReason = $state('');
  let voidResult = $state<{ voided: number; refused: number } | null>(null);
  let voidError = $state('');

  async function bulkVoid(): Promise<void> {
    if (bulkRunning) return;
    voidResult = null;
    voidError = '';
    if (claimSelection.ids.length === 0) {
      voidError = 'Select the claims to void.';
      return;
    }
    const reason = voidReasons.list.some((r) => r.reason === voidReason) ? voidReason : '';
    bulkRunning = true;
    try {
      voidResult = await bulkVoidClaims(sheet, claimSelection.ids, reason);
      claimSelection.ids = [];
      voidReason = '';
    } catch {
      voidError = 'Could not void those claims.';
    } finally {
      bulkRunning = false;
    }
  }

  /** The bulk grade form, and its last result (how many were changed); gone while it runs. */
  let bulkGrade = $state<Grade>('A');
  let bulkGradeFrom = $state('');
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGrading = $state(false);

  async function applyBulkGrade(): Promise<void> {
    if (bulkGrading) return;
    bulkGraded = null;
    bulkGradeError = '';
    bulkRetireError = '';
    bulkHoldError = '';
    const from = bulkGradeFrom.trim();
    const ids = personSelection.ids.filter((id) => people.list.some((p) => p.id === id));
    if (ids.length === 0) {
      bulkGradeError = 'Select the people to grade.';
      return;
    }
    if (from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      bulkGradeError = 'A grade\'s from-date is yyyy-mm-dd, or blank for the sheet\'s today.';
      return;
    }
    bulkGrading = true;
    try {
      bulkGraded = await bulkGradePeople(sheet, ids, bulkGrade, from);
      personSelection.ids = [];
    } catch {
      bulkGradeError = 'Could not grade those people.';
    } finally {
      bulkGrading = false;
    }
  }

  /** The bulk retire form, and its last result (how many were retired); gone while it runs. */
  let bulkRetireDate = $state('');
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');

  async function applyBulkRetire(): Promise<void> {
    if (bulkGrading) return;
    bulkRetired = null;
    bulkRetireError = '';
    bulkGradeError = '';
    bulkHoldError = '';
    const date = bulkRetireDate.trim();
    const ids = personSelection.ids.filter((id) => people.list.some((p) => p.id === id));
    if (ids.length === 0) {
      bulkRetireError = 'Select the people to retire.';
      return;
    }
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      bulkRetireError = 'A retirement date is yyyy-mm-dd, or blank for the sheet\'s today.';
      return;
    }
    bulkGrading = true;
    try {
      bulkRetired = await bulkRetirePeople(sheet, ids, date);
      personSelection.ids = [];
    } catch {
      bulkRetireError = 'Could not retire those people.';
    } finally {
      bulkGrading = false;
    }
  }

  /** The bulk hold form, and its last result (how many were held); gone while it runs. */
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');

  async function applyBulkHold(): Promise<void> {
    if (bulkGrading) return;
    bulkHeld = null;
    bulkHoldError = '';
    bulkGradeError = '';
    bulkRetireError = '';
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    const ids = personSelection.ids.filter((id) => people.list.some((p) => p.id === id));
    if (ids.length === 0) {
      bulkHoldError = 'Select the people to hold.';
      return;
    }
    if ((from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      bulkHoldError = 'A hold\'s dates are yyyy-mm-dd: a blank from-date is the sheet\'s today, a blank to-date no end.';
      return;
    }
    bulkGrading = true;
    try {
      bulkHeld = await bulkHoldPeople(sheet, ids, from, to);
      personSelection.ids = [];
    } catch {
      bulkHoldError = 'Could not hold those people.';
    } finally {
      bulkGrading = false;
    }
  }

  /** The people this user may see on the list: everyone, or for a restricted user only their own
   *  person, their crews' people and the people this screen added since the sheet was loaded. Every figure still counts everyone. */
  const visiblePeople = $derived.by(() => {
    if (roles.mine !== 'restricted') return people.list;
    const ids = crewmateIds(session.user ?? '');
    return people.list.filter((p) => ids.has(p.id) || people.addedHere.includes(p.id));
  });
  const listedPeople = $derived(peopleView.showRetired ? visiblePeople : visiblePeople.filter((p) => !isRetired(p)));

  /** Compares two people by the screen's sort key; 0 for equal keys (the sort is stable, so they
   *  keep list order). A due-total of n/a goes last. */
  function comparePeople(a: Person, b: Person): number {
    switch (peopleView.sortBy) {
      case 'name': {
        const x = nameKey(a.name), y = nameKey(b.name);
        return x < y ? -1 : x > y ? 1 : 0;
      }
      case 'grade': {
        const x = gradeNow(a) ?? '', y = gradeNow(b) ?? '';
        return x < y ? -1 : x > y ? 1 : 0;
      }
      case 'due-total': {
        const x = personDueCents(a), y = personDueCents(b);
        if (x === null || y === null) return x === y ? 0 : x === null ? 1 : -1;
        return x - y;
      }
      default:
        return 0;
    }
  }

  /** The people as listed on this screen: in list order, or sorted by the screen's sort key. */
  const shownPeople = $derived(peopleView.sortBy === 'added' ? listedPeople : [...listedPeople].sort(comparePeople));

  const claimedTotal = $derived(claims.list.reduce((sum, c) => sum + (countsClaimed(c) ? cents(c.amount) : 0), 0));
  const personDue = personDueCents;
  const overdueTotals = $derived(sheetOverdue());
  /** The sheet's due-total: everyone's due-total added up, skipping n/a. */
  const dueTotal = $derived(sheetDueCents());
  /** The sheet's settled-total and open-total: everyone's added up, not trimmed. */
  const splitTotals = $derived(sheetSplit());
  /** The sheet's due of OPEN and PENDING claims that count, by age: everyone's buckets added up, not trimmed. */
  const agedTotals = $derived(sheetAged());

  /** Download everyone, retired people included, in list order, as the row shows them. */
  function exportPeople(): void {
    const lines = [['name', 'grade', 'retired-from', 'due-total'],
      ...people.list.map((p) => [p.name, gradeNow(p), p.retiredFrom ?? '', dueText(personDue(p))])];
    downloadCsv(lines, `people-${sheet}.csv`);
  }

  /** Download every claim, retired people's included: people in list order, each person's claims
   *  oldest first, with the figures as each claim's row shows them. */
  function exportClaims(): void {
    const lines = [['person', 'number', 'date', 'amount', 'due', 'status', 'period'],
      ...people.list.flatMap((p) => claimsOf(p.id).slice().reverse().map((c) => [
        p.name, c.number == null ? '' : String(c.number), c.date, c.amount,
        dueText(claimDueCents(c, p.grades)), c.status, periodOf(c.dueBy)?.name ?? '']))];
    downloadCsv(lines, `claims-${sheet}.csv`);
  }

  /** Download each person's figure and carried figure for each period: people in list order,
   *  periods in the order they were added, with the figures as each person's row shows them. */
  function exportPeriods(): void {
    const added = periods.list.slice().sort((a, b) => a.id - b.id);
    const lines = [['person', 'period', 'figure', 'carried'],
      ...people.list.flatMap((p) => added.map((per) => [
        p.name, per.name, money(personPeriodDueCents(p, per)), money(personPeriodCarriedCents(p, per))]))];
    downloadCsv(lines, `periods-${sheet}.csv`);
  }

  /** Download the people of the whole tree the sheet is in: this sheet's first in list order,
   *  then the other sheets' by sheet id. */
  async function exportTree(): Promise<void> {
    const rows = await getJson<{ sheet: string; name: string; grade: string; dueTotal: string }[]>(
      `/api/sheets/${encodeURIComponent(sheet)}/tree/people`);
    downloadCsv([['sheet', 'name', 'grade', 'due-total'],
      ...rows.map((r) => [r.sheet, r.name, r.grade, r.dueTotal])], `tree-${sheet}.csv`);
  }

  /** Download the person's statement: each claim their last statement bound, oldest first, with
   *  the bound figure as the claim's row shows it. */
  function exportStatement(p: Person): void {
    delete personErrors[p.id];
    const lines = [['number', 'date', 'amount', 'figure', 'status'],
      ...claimsOf(p.id).filter((c) => c.stated).slice().reverse().map((c) => [
        c.number ?? '', c.date, c.amount, dueText(claimDueCents(c, p.grades)), c.status])];
    downloadCsv(lines, `statement-${sheet}-${p.id}.csv`);
  }

  /** Download the person's row: one line per cell, with the value as the row shows it. */
  function exportPerson(p: Person): void {
    delete personErrors[p.id];
    downloadCsv([['cell', 'value'],
      ['person-name', shownName(p)],
      ['person-grade', gradeNow(p)],
      ['person-claimed', fig(money(claimedCents(p.id)))],
      ['person-due-total', fig(dueText(personDue(p)))],
      ['person-statement-count', String(p.statementCount)],
      ['person-overdue-total', fig(money(personOverdue(p).total))],
      ['person-hold', p.held ? 'yes' : 'no'],
      ['person-retired', isRetired(p) ? 'yes' : 'no'],
      ['person-aliases', p.aliases.join(', ')],
      ['person-score', String(personScore(p))]], `person-${sheet}-${p.id}.csv`);
  }

  function openEditor(p: Person): void {
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeNow(p);
    gradeFrom = '';
    terms = p.terms === null ? '' : String(p.terms);
    termsFrom = '';
    contact = p.contact ?? '';
    tags = p.tags.join(', ');
    error = '';
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    gradeFrom = '';
    terms = '';
    termsFrom = '';
    contact = '';
    tags = '';
    error = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing
    error = '';
    if (name.trim() === '') {
      error = 'A person needs a name.';
      return;
    }
    if (gradeFrom.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(gradeFrom.trim())) {
      error = 'A grade\'s from-date is yyyy-mm-dd, or blank for the sheet\'s today.';
      return;
    }
    if (termsFrom.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(termsFrom.trim())) {
      error = 'A terms from-date is yyyy-mm-dd, or blank for the beginning of time.';
      return;
    }
    if (terms.trim() !== '' && !/^\d+$/.test(terms.trim())) {
      // refused terms save nothing and close the editor: the form is back to adding a person
      reset();
      error ='Terms are a whole number of days, 0 or more, or blank for none.';
      return;
    }
    saving = true;
    try {
      if (editingId === null) await addPerson(sheet, name, grade, terms.trim(), contact.trim(), tags, termsFrom.trim());
      else await updatePerson(sheet, editingId, name, grade, gradeFrom.trim(), terms.trim(), contact.trim(), tags, editingVersion, termsFrom.trim());
      reset();
    } catch (e) {
      if (e instanceof StaleEdit) {
        // the editor now shows (and holds) the person as it is stored
        editingVersion = e.current.version;
        name = e.current.name;
        grade = gradeNow(e.current);
        terms = e.current.terms === null ? '' : String(e.current.terms);
        contact = e.current.contact ?? '';
        tags = e.current.tags.join(', ');
        error = 'Someone else saved this person meanwhile; the form now shows their values.';
      } else if (e instanceof HttpError && e.status === 409
        && String((e.body as { title?: string } | null)?.title ?? '').includes('contact')) {
        error = 'That contact is already in use on this sheet.';
      } else if (e instanceof HttpError && e.status === 409
        && String((e.body as { title?: string } | null)?.title ?? '').includes('retired')) {
        error = 'That grade is retired: it cannot be chosen.';
      } else if (e instanceof HttpError && e.status === 409) error = 'That name is already in use on this sheet.';
      else error = editingId === null ? 'Could not add that person.' : 'Could not save that person.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="people">
  <h3>People</h3>
  <QuickAdd {sheet} />
  <PasteClaims {sheet} />
  <ImportOpenings {sheet} />
  <ImportPeople {sheet} />
  <PlanGenerate {sheet} />
  <label>
    <input type="checkbox" data-testid="show-retired" bind:checked={peopleView.showRetired} />
    Show retired
  </label>
  <label>
    Sort by
    <select data-testid="sort-by" bind:value={peopleView.sortBy}>
      {#each PEOPLE_SORTS as k (k)}<option value={k}>{k}</option>{/each}
    </select>
  </label>
  <fieldset>
    <legend>Columns</legend>
    {#each COLUMNS as col (col)}
      <label>
        <input type="checkbox" data-testid="column-{col}" checked={shown(col)} onchange={(e) => setShown(col, e.currentTarget.checked)} />
        {col}
      </label>
    {/each}
  </fieldset>
  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>
  <button type="button" data-testid="export-tree" onclick={exportTree}>Export tree CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods CSV</button>
  {#if people.list.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead>
        <tr><th></th><th>Name</th><th>Came from</th>{#if shown('aliases')}<th>Aliases</th>{/if}<th>Clashing</th><th>Grade</th>{#if shown('terms')}<th>Terms</th>{/if}{#if shown('contact')}<th>Contact</th>{/if}<th>Tags</th>{#if shown('claimed')}<th>Claimed</th>{/if}{#if shown('due-total')}<th>Due</th>{/if}<th>Settled</th><th>Open</th><th>Open claims</th><th>Settled claims</th><th>Score</th><th>Band</th>{#each periods.list as per (per.id)}<th>{per.name}</th><th>{per.name} carried</th>{/each}{#if shown('excess')}<th>Excess</th>{/if}<th>Cut total</th>{#if shown('overdue-count')}<th>Overdue</th>{/if}{#if shown('overdue-total')}<th>Overdue due</th>{/if}<th>Aged 0–30</th><th>Aged 31–60</th><th>Aged 61+</th>{#if shown('statement-count')}<th>Statements</th>{/if}{#if shown('stated-total')}<th>Last stated</th>{/if}{#if shown('statement-date')}<th>Stated on</th>{/if}<th>Statement lines</th>{#if shown('retired')}<th>Retired</th>{/if}<th>Retired from</th><th>Past retirements</th><th>Timeline</th><th>Snapshots</th><th>Active</th>{#if shown('hold')}<th>Hold</th>{/if}<th>Flag</th><th>Approver</th><th>Watched</th>{#if shown('patrons')}<th>Patrons</th>{/if}{#if shown('backing')}<th>Backing</th>{/if}<th></th><th>Plans</th><th>Claims</th></tr>
      </thead>
      <tbody>
        {#each shownPeople as p (p.id)}
          <!-- the next action taken on the row, its claims' included, clears the row's last error -->
          <tr data-testid="person-row-{p.id}" onclickcapture={() => delete personErrors[p.id]} oninputcapture={() => delete personErrors[p.id]}>
            <td>
              <input
                type="checkbox"
                data-testid="person-select"
                checked={personSelection.ids.includes(p.id)}
                onchange={(e) => { bulkGradeError = ''; bulkRetireError = ''; togglePersonSelected(p.id, e.currentTarget.checked); }}
              />
            </td>
            <td data-testid="person-name">{shownName(p)}</td>
            <td data-testid="person-origin">{p.origin ?? ''}</td>
            {#if shown('aliases')}<td data-testid="person-aliases">{p.aliases.join(', ')}</td>{/if}
            <td data-testid="person-clashing">{p.clashing ? 'yes' : 'no'}</td>
            <td data-testid="person-grade">{gradeNow(p)}</td>
            {#if shown('terms')}<td data-testid="person-terms">{p.terms ?? ''}</td>{/if}
            {#if shown('contact')}<td data-testid="person-contact">{p.contact ?? ''}</td>{/if}
            <td data-testid="person-tags">{p.tags.join(', ')}</td>
            {#if shown('claimed')}<td data-testid="person-claimed">{fig(money(claimedCents(p.id)))}</td>{/if}
            {#if shown('due-total')}<td data-testid="person-due-total">{fig(dueText(personDue(p)))}</td>{/if}
            <td data-testid="person-settled-total">{fig(money(personSplit(p).settled))}</td>
            <td data-testid="person-open-total">{fig(money(personSplit(p).open))}</td>
            <td data-testid="person-claims-OPEN-count">{personStatusCount(p, 'OPEN')}</td>
            <td data-testid="person-claims-SETTLED-count">{personStatusCount(p, 'SETTLED')}</td>
            <td data-testid="person-score">{personScore(p)}</td>
            <td data-testid="person-band">{scoreBand(personScore(p)) ?? ''}</td>
            {#each periods.list as per (per.id)}
              <td data-testid="person-period-{per.name}-due-total">{fig(money(personPeriodDueCents(p, per)))}</td>
              <td data-testid="person-period-{per.name}-carried">{fig(money(personPeriodCarriedCents(p, per)))}</td>
            {/each}
            {#if shown('excess')}<td data-testid="person-excess">{fig(money(personExcessCents(p)))}</td>{/if}
            <td data-testid="person-cut-total">{fig(personCutTotal(p.id))}</td>
            {#if shown('overdue-count')}<td data-testid="person-overdue-count">{personOverdue(p).count}</td>{/if}
            {#if shown('overdue-total')}<td data-testid="person-overdue-total">{fig(money(personOverdue(p).total))}</td>{/if}
            <td data-testid="person-aged-0-30">{fig(money(personAged(p).d0to30))}</td>
            <td data-testid="person-aged-31-60">{fig(money(personAged(p).d31to60))}</td>
            <td data-testid="person-aged-61">{fig(money(personAged(p).d61))}</td>
            {#if shown('statement-count')}<td data-testid="person-statement-count">{p.statementCount}</td>{/if}
            {#if shown('stated-total')}<td data-testid="person-stated-total">{fig(p.statedTotal ?? '')}</td>{/if}
            {#if shown('statement-date')}<td data-testid="person-statement-date">{p.statementDate ?? ''}</td>{/if}
            <td>
              {#each p.statements as st, i (i)}
                <div data-testid="person-statement-line-line">{st.date} {fig(st.dueTotal)}</div>
              {/each}
            </td>
            {#if shown('retired')}<td data-testid="person-retired">{isRetired(p) ? 'yes' : 'no'}</td>{/if}
            <td data-testid="person-retired-from">{p.retiredFrom ?? ''}</td>
            <td>
              {#each p.retirements as r, i (i)}
                <div data-testid="person-retirement-line">{r.from} to {r.to}</div>
              {/each}
            </td>
            <td>
              {#each timelineOf(p) as line, i (i)}
                <div data-testid="person-timeline-line">{line}</div>
              {/each}
            </td>
            <td>
              {#each p.snapshots as s, i (i)}
                <div data-testid="person-snapshot-line">{s.day} {s.dueTotal}</div>
              {/each}
            </td>
            <td data-testid="person-active">{isActive(p) ? 'yes' : 'no'}</td>
            {#if shown('hold')}
              <td>
                <span data-testid="person-hold">{p.held ? 'yes' : 'no'}</span>
                {#each p.holds as h, i (i)}
                  <div data-testid="person-hold-line">{h.from} – {h.to ?? 'open'}</div>
                {/each}
              </td>
            {/if}
            <td data-testid="person-flag-shown">{p.flag ?? ''}</td>
            <td>
              <span data-testid="person-approver">{p.approver ?? ''}</span>
              <input
                data-testid="person-approver-input"
                placeholder="approver"
                bind:value={approverInputs[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-approver-save" onclick={() => saveApprover(p)}>Set approver</button>
            </td>
            <td>
              <span data-testid="person-watched">{isWatched(p) ? 'yes' : 'no'}</span>
              <button type="button" data-testid="person-watch" onclick={() => watch(p)}>{isWatched(p) ? 'Unwatch' : 'Watch'}</button>
            </td>
            {#if shown('patrons')}<td data-testid="person-patrons">{patronNames(p).join(', ')}</td>{/if}
            {#if shown('backing')}<td data-testid="person-backing">{fig(money(backing(p)))}</td>{/if}
            <td>
              <button type="button" data-testid="person-move-up" onclick={() => move(p, 'up')}>Up</button>
              <button type="button" data-testid="person-move-down" onclick={() => move(p, 'down')}>Down</button>
              <select
                data-testid="person-inline-grade"
                value={inlineGrades[p.id] ?? gradeNow(p)}
                onchange={(e) => { delete personErrors[p.id]; inlineGrades[p.id] = e.currentTarget.value as Grade; }}
              >
                {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
              </select>
              <button type="button" data-testid="person-inline-grade-save" onclick={() => inlineGrade(p)}>Save grade</button>
              <button type="button" data-testid="person-edit-{p.id}" onclick={() => { delete personErrors[p.id]; openEditor(p); }}>Edit</button>
              <input
                data-testid="person-statement-asof"
                placeholder="as of yyyy-mm-dd"
                bind:value={statementAsOfs[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-statement" onclick={() => statement(p)}>Statement</button>
              <button type="button" data-testid="person-unstate" onclick={() => unstate(p)}>Cancel statement</button>
              <button type="button" data-testid="person-export-statement" onclick={() => exportStatement(p)}>Export statement</button>
              <button type="button" data-testid="person-export" onclick={() => exportPerson(p)}>Export row</button>
              <input
                data-testid="person-retire-date"
                placeholder="yyyy-mm-dd"
                bind:value={retireDates[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-retire" onclick={() => retire(p)}>Retire</button>
              <button type="button" data-testid="person-unretire" onclick={() => unretire(p)}>Unretire</button>
              <input
                data-testid="person-hold-from"
                placeholder="hold from yyyy-mm-dd"
                bind:value={holdFroms[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <input
                data-testid="person-hold-to"
                placeholder="hold to (blank: no end)"
                bind:value={holdTos[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-hold-toggle" onclick={() => hold(p)}>Hold</button>
              <input
                data-testid="person-flag-reason"
                placeholder="flag reason"
                bind:value={flagReasons[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <input
                data-testid="person-flag-until"
                placeholder="flag until yyyy-mm-dd"
                bind:value={flagUntils[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-flag" onclick={() => flag(p)}>Flag</button>
              <select
                data-testid="person-patron-select"
                bind:value={patronPicks[p.id]}
                onchange={() => delete patronErrors[p.id]}
              >
                <option value="">Patron…</option>
                {#each patronChoices(p) as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
              </select>
              <button type="button" data-testid="person-patron-add" onclick={() => patron(p)}>Add patron</button>
              <input
                data-testid="person-alias-input"
                placeholder="alias"
                bind:value={aliasInputs[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-alias-add" onclick={() => alias(p)}>Add alias</button>
              <select
                data-testid="person-merge-into"
                bind:value={mergePicks[p.id]}
                onchange={() => delete personErrors[p.id]}
              >
                <option value="">Merge into…</option>
                {#each people.list as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
              </select>
              <button type="button" data-testid="person-merge" onclick={() => merge(p)}>Merge</button>
              <button type="button" data-testid="person-merge-undo" onclick={() => mergeUndo(p)}>Undo merge</button>
              <input
                data-testid="person-transfer-to"
                placeholder="sheet id"
                bind:value={transferTargets[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-transfer" onclick={() => transfer(p)}>Transfer</button>
              <button type="button" data-testid="person-transfer-undo" onclick={() => transferUndo(p)}>Undo transfer</button>
              {#if patronErrors[p.id]}<p data-testid="person-patron-error" role="alert">{patronErrors[p.id]}</p>{/if}
              {#if personErrors[p.id]}<p data-testid="person-error" role="alert">{personErrors[p.id]}</p>{/if}
            </td>
            <td><PersonPlans {sheet} personId={p.id} /></td>
            <td><PersonClaims {sheet} personId={p.id} grades={p.grades} /></td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  <div data-testid="bulk-claims">
    <button type="button" data-testid="bulk-open" disabled={bulkRunning} onclick={bulkOpen}>Open selected claims</button>
    {#if bulkResult}
      <span>Opened <strong data-testid="bulk-opened">{bulkResult.opened}</strong>,
        refused <strong data-testid="bulk-refused">{bulkResult.refused}</strong></span>
    {/if}
    {#if bulkError}<p data-testid="bulk-open-error" role="alert">{bulkError}</p>{/if}
    <button type="button" data-testid="bulk-settle" disabled={bulkRunning} onclick={bulkSettle}>Settle selected claims</button>
    {#if settleResult}
      <span>Settled <strong data-testid="bulk-settled">{settleResult.settled}</strong>,
        refused <strong data-testid="bulk-settle-refused">{settleResult.refused}</strong></span>
    {/if}
    <span>Last batch <strong data-testid="bulk-settle-batch">{session.lastBatch ?? ''}</strong></span>
    {#if settleError}<p data-testid="bulk-settle-error" role="alert">{settleError}</p>{/if}
    <select data-testid="bulk-reassign-to" aria-label="Move selected claims to" bind:value={reassignTo} onchange={() => (reassignError = '')}>
      <option value="">move to…</option>
      {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="bulk-reassign" disabled={bulkRunning} onclick={bulkReassign}>Move selected claims</button>
    {#if reassignResult}
      <span>Moved <strong data-testid="bulk-reassigned">{reassignResult.reassigned}</strong>,
        refused <strong data-testid="bulk-reassign-refused">{reassignResult.refused}</strong></span>
    {/if}
    {#if reassignError}<p data-testid="bulk-reassign-error" role="alert">{reassignError}</p>{/if}
    <input data-testid="bulk-redate-date" aria-label="Re-date selected claims to" placeholder="re-date to yyyy-mm-dd" bind:value={redateTo} oninput={() => (redateError = '')} />
    <button type="button" data-testid="bulk-redate" disabled={bulkRunning} onclick={bulkRedate}>Re-date selected claims</button>
    {#if redateResult}
      <span>Re-dated <strong data-testid="bulk-redated">{redateResult.redated}</strong>,
        refused <strong data-testid="bulk-redate-refused">{redateResult.refused}</strong></span>
    {/if}
    {#if redateError}<p data-testid="bulk-redate-error" role="alert">{redateError}</p>{/if}
    {#if voidReasons.list.length > 0}
      <select data-testid="bulk-void-reason" aria-label="Void selected claims with reason" bind:value={voidReason} onchange={() => (voidError = '')}>
        <option value="">void reason…</option>
        {#each voidReasons.list as r (r.reason)}<option value={r.reason}>{r.reason}</option>{/each}
      </select>
    {/if}
    <button type="button" data-testid="bulk-void" disabled={bulkRunning} onclick={bulkVoid}>Void selected claims</button>
    {#if voidResult}
      <span>Voided <strong data-testid="bulk-voided">{voidResult.voided}</strong>,
        refused <strong data-testid="bulk-void-refused">{voidResult.refused}</strong></span>
    {/if}
    {#if voidError}<p data-testid="bulk-void-error" role="alert">{voidError}</p>{/if}
  </div>
  <div data-testid="bulk-people">
    <select data-testid="bulk-grade" bind:value={bulkGrade} onchange={() => (bulkGradeError = '')}>
      {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
    </select>
    <input data-testid="bulk-grade-from" placeholder="from yyyy-mm-dd" bind:value={bulkGradeFrom} oninput={() => (bulkGradeError = '')} />
    <button type="button" data-testid="bulk-grade-apply" disabled={bulkGrading} onclick={applyBulkGrade}>Grade selected people</button>
    {#if bulkGraded !== null}<span>Changed <strong data-testid="bulk-graded">{bulkGraded}</strong></span>{/if}
    <input data-testid="bulk-retire-date" placeholder="retire from yyyy-mm-dd" bind:value={bulkRetireDate} oninput={() => (bulkRetireError = '')} />
    <button type="button" data-testid="bulk-retire" disabled={bulkGrading} onclick={applyBulkRetire}>Retire selected people</button>
    {#if bulkRetired !== null}<span>Retired <strong data-testid="bulk-retired">{bulkRetired}</strong></span>{/if}
    <input data-testid="bulk-hold-from" placeholder="hold from yyyy-mm-dd" bind:value={bulkHoldFrom} oninput={() => (bulkHoldError = '')} />
    <input data-testid="bulk-hold-to" placeholder="hold to yyyy-mm-dd" bind:value={bulkHoldTo} oninput={() => (bulkHoldError = '')} />
    <button type="button" data-testid="bulk-hold" disabled={bulkGrading} onclick={applyBulkHold}>Hold selected people</button>
    {#if bulkHeld !== null}<span>Held <strong data-testid="bulk-held">{bulkHeld}</strong></span>{/if}
    {#if bulkGradeError || bulkRetireError || bulkHoldError}<p data-testid="person-error" role="alert">{bulkGradeError || bulkRetireError || bulkHoldError}</p>{/if}
  </div>
  <p>Claimed total <strong data-testid="rollup-claimed-total">{fig(money(claimedTotal))}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{fig(money(dueTotal))}</strong></p>
  <p>Settled total <strong data-testid="rollup-settled-total">{fig(money(splitTotals.settled))}</strong>,
    open total <strong data-testid="rollup-open-total">{fig(money(splitTotals.open))}</strong></p>
  <p>Overdue <strong data-testid="rollup-overdue-count">{overdueTotals.count}</strong>,
    due <strong data-testid="rollup-overdue-total">{fig(money(overdueTotals.total))}</strong></p>
  <p>Aged 0–30 days <strong data-testid="rollup-aged-0-30">{fig(money(agedTotals.d0to30))}</strong>,
    31–60 days <strong data-testid="rollup-aged-31-60">{fig(money(agedTotals.d31to60))}</strong>,
    61+ days <strong data-testid="rollup-aged-61">{fig(money(agedTotals.d61))}</strong></p>
  <p>Cut total <strong data-testid="rollup-cut-total">{fig(sheetCutTotal())}</strong></p>

  <form data-testid="person-form" onsubmit={submit}>
    <h4>{editingId === null ? 'Add a person' : 'Edit person'}</h4>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Grade from
      <input data-testid="person-form-grade-from" placeholder="yyyy-mm-dd" bind:value={gradeFrom} oninput={() => (error = '')} />
    </label>
    <label>
      Terms (days)
      <input data-testid="person-form-terms" inputmode="numeric" placeholder="none" bind:value={terms} oninput={() => (error = '')} />
    </label>
    <label>
      Terms from
      <input data-testid="person-form-terms-from" placeholder="yyyy-mm-dd" bind:value={termsFrom} oninput={() => (error = '')} />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" placeholder="none" bind:value={contact} oninput={() => (error = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" placeholder="comma separated" bind:value={tags} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
