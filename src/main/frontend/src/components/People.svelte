<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import { HttpError } from '../api/http';
  import { downloadCsv } from '../csv';
  import {
    people,
    peopleView,
    peopleSort,
    PEOPLE_SORTS,
    type PeopleSort,
    addPerson,
    updatePerson,
    takeStatement,
    cancelStatement,
    retirePerson,
    unretirePerson,
    movePerson,
    holdPerson,
    watchPerson,
    isWatched,
    flagPerson,
    flagReason,
    approverOf,
    setApprover,
    addPatron,
    addAlias,
    mergePerson,
    undoMerge,
    transferPerson,
    undoTransfer,
    isRetired,
    poolMemberRetired,
    poolMemberHeld,
    personSelection,
    setPersonSelected,
    bulkGradePeople,
    gradePerson,
    bulkRetirePeople,
    bulkHoldPeople,
    StaleEdit,
    GRADES,
    type Grade,
    type Person,
  } from '../state/people.svelte';
  import { money, claims, claimsOf, personStatusCount, isBound, claimedBy, claimedTotal, isActive, claimSelection, bulkOpenClaims, bulkSettleClaims, bulkReassignClaims, bulkRedateClaims, bulkVoidClaims, personTagsOf } from '../state/claims.svelte';
  import {
    personDue,
    personDueCents,
    personSettledTotal,
    personScore,
    personBand,
    personOpenTotal,
    sheetSettledTotal,
    sheetOpenTotal,
    personBacking,
    patronShares,
    personExcess,
    sheetDueTotal,
    personOverdueCount,
    personOverdueTotal,
    personAgedDue,
    sheetAgedDue,
    overdueCount,
    sheetOverdueTotal,
    trimmedSum,
    claimDue,
  } from '../state/rates.svelte';
  import { gradeNow, nameWithGrade } from '../state/grades';
  import { showsColumn, type PeopleColumn } from '../state/columns.svelte';

  // The switchable columns the totals row spans before its first figure and between its figures.
  const LEAD_COLUMNS: PeopleColumn[] = ['aliases', 'terms', 'contact'];
  const MIDDLE_COLUMNS: PeopleColumn[] = ['statement-count', 'stated-total', 'statement-date', 'retired', 'hold', 'patrons', 'backing'];
  function hiddenOf(list: PeopleColumn[]): number {
    return list.filter((c) => !showsColumn(c)).length;
  }
  import { pools, personCutCents } from '../state/pools.svelte';
  import { session } from '../state/session.svelte';
  import { GRADE_TERMS, settings, roleOf } from '../state/settings.svelte';
  import { crews } from '../state/crews.svelte';
  import { periods, personPeriodDue, personPeriodCarried, periodOf } from '../state/periods.svelte';
  import { voidReasons, refreshVoidReasons } from '../state/voidReasons.svelte';
  import PersonClaims from './PersonClaims.svelte';
  import { timelineOf } from '../state/timeline';
  import PersonPlans from './PersonPlans.svelte';
  import QuickAdd from './QuickAdd.svelte';
  import PasteClaims from './PasteClaims.svelte';
  import ImportPeople from './ImportPeople.svelte';

  // Each person's cut total in hundredths, by person id, from the pools and the sheet's pot.
  const cutCents = $derived(personCutCents(pools.list, settings.values['pot'] ?? '', poolMemberRetired, poolMemberHeld));
  // The sheet's cut total: everyone's cut total added up, less the highest and the lowest when there
  // are three or more people.
  const sheetCutCents = $derived(Number(trimmedSum(people.list.map((p) => BigInt(cutCents.get(p.id) ?? 0)))));

  let name = $state('');
  let grade = $state<Grade>('A');
  // The date the grade is recorded from; blank is the sheet's today.
  let gradeFrom = $state('');
  // The person's own terms in whole days; blank for none.
  let terms = $state('');
  // The date the terms are recorded from; blank is the beginning of time.
  let termsFrom = $state('');
  // The person's contact; blank for none. Stored trimmed and lower-cased.
  let contact = $state('');
  // The person's tags, comma separated; blank for none. Stored trimmed, lower-cased, without repeats.
  let tags = $state('');
  let editingId = $state<number | null>(null);
  // The version of the person the editor loaded, sent back with the save.
  let editingVersion = 0;
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;
  // A refused row action, shown on the person it belongs to.
  let rowError = $state<{ id: number; message: string } | null>(null);
  // People whose statement is waiting for its answer: another press meanwhile is ignored.
  const stating = new Set<number>();
  // The as-of date typed beside each row's statement button; blank takes the statement now.
  let statementDates = $state<Record<number, string>>({});
  // People whose retire is waiting for its answer: another press meanwhile is ignored.
  const retiring = new Set<number>();
  // People whose hold is waiting for its answer: another press meanwhile is ignored.
  const holding = new Set<number>();
  // People whose watch toggle is waiting for its answer: another press meanwhile is ignored.
  const watching = new Set<number>();
  // The hold dates typed on each row, not yet added: blank from is the sheet's today, blank to is open-ended.
  let holdFroms = $state<Record<number, string>>({});
  let holdTos = $state<Record<number, string>>({});
  // The flag entries typed on each row, and the rows whose flag is waiting for its answer.
  let flagReasons = $state<Record<number, string>>({});
  let flagUntils = $state<Record<number, string>>({});
  const flagging = new Set<number>();
  // The approver typed on each row, and the rows whose approver is waiting for its answer.
  let approverInputs = $state<Record<number, string>>({});
  const approving = new Set<number>();
  // People whose add-patron is waiting for its answer: another press meanwhile is ignored.
  const patronAdding = new Set<number>();
  // The patron chosen on each row (a person id), not yet added.
  let patronChoices = $state<Record<number, number | undefined>>({});
  // A refused add-patron, shown on the person it belongs to.
  let patronError = $state<{ id: number; message: string } | null>(null);

  /** The person's patrons as `<name> <share>`, sorted by name, comma and space separated. */
  function patronNames(person: Person): string {
    return patronShares(person, people.list)
      .map(({ patron, share }) => ({ name: patron.name, shown: nameWithGrade(patron), share: money(Number(share)) }))
      .sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0))
      .map((p) => `${p.shown} ${p.share}`)
      .join(', ');
  }

  async function addPatronTo(person: Person): Promise<void> {
    if (patronAdding.has(person.id)) return;
    patronError = null;
    rowError = null;
    const patronId = patronChoices[person.id];
    if (patronId === undefined) {
      patronError = { id: person.id, message: 'Choose a patron.' };
      return;
    }
    if (patronId === person.id) {
      patronError = { id: person.id, message: 'A person cannot be their own patron.' };
      return;
    }
    if (person.patrons.includes(patronId)) {
      patronError = { id: person.id, message: 'That person is already a patron.' };
      return;
    }
    patronAdding.add(person.id);
    try {
      await addPatron(person.id, patronId);
      patronChoices[person.id] = undefined;
    } catch {
      patronError = { id: person.id, message: 'Could not add the patron.' };
    } finally {
      patronAdding.delete(person.id);
    }
  }

  // People whose add-alias is waiting for its answer: another press meanwhile is ignored.
  const aliasAdding = new Set<number>();
  // The alias typed on each row, not yet added.
  let aliasInputs = $state<Record<number, string>>({});

  async function addAliasTo(person: Person): Promise<void> {
    if (aliasAdding.has(person.id)) return;
    rowError = null;
    patronError = null;
    const alias = (aliasInputs[person.id] ?? '').trim();
    if (alias === '') {
      rowError = { id: person.id, message: 'Type an alias.' };
      return;
    }
    aliasAdding.add(person.id);
    try {
      await addAlias(person.id, alias);
      aliasInputs[person.id] = '';
    } catch (e) {
      rowError = {
        id: person.id,
        message: e instanceof HttpError && e.status === 409
          ? 'That name or alias is already in use on this sheet.'
          : 'Could not add the alias.',
      };
    } finally {
      aliasAdding.delete(person.id);
    }
  }

  // People whose merge is waiting for its answer: another press meanwhile is ignored.
  const merging = new Set<number>();
  // The person chosen on each row to merge it into (a person id), not yet merged.
  let mergeChoices = $state<Record<number, number | undefined>>({});

  async function mergeInto(person: Person): Promise<void> {
    if (merging.has(person.id)) return;
    rowError = null;
    patronError = null;
    const intoId = mergeChoices[person.id];
    if (intoId === undefined) {
      rowError = { id: person.id, message: 'Choose the person to merge into.' };
      return;
    }
    if (intoId === person.id) {
      rowError = { id: person.id, message: 'A person cannot be merged into themself.' };
      return;
    }
    merging.add(person.id);
    try {
      await mergePerson(person.id, intoId);
      mergeChoices[person.id] = undefined;
    } catch (e) {
      rowError = {
        id: person.id,
        message: e instanceof HttpError && e.status === 409
          ? 'Only a steward can merge, and neither person may be retired.'
          : 'Could not merge the person.',
      };
    } finally {
      merging.delete(person.id);
    }
  }

  async function undoMergeInto(person: Person): Promise<void> {
    if (merging.has(person.id)) return;
    rowError = null;
    patronError = null;
    merging.add(person.id);
    try {
      await undoMerge(person.id);
    } catch (e) {
      rowError = {
        id: person.id,
        message: e instanceof HttpError && (e.status === 409 || e.status === 403)
          ? 'Only the steward who made the last merge into this person can undo it, on the day it was made.'
          : 'Could not undo the merge.',
      };
    } finally {
      merging.delete(person.id);
    }
  }

  // People whose transfer is waiting for its answer: another press meanwhile is ignored.
  const transferring = new Set<number>();
  // The sheet id typed on each row to transfer the person to.
  let transferTargets = $state<Record<number, string>>({});

  async function transfer(person: Person): Promise<void> {
    if (transferring.has(person.id)) return;
    rowError = null;
    patronError = null;
    const to = (transferTargets[person.id] ?? '').trim();
    if (to === '') {
      rowError = { id: person.id, message: 'Type the id of the sheet to transfer to.' };
      return;
    }
    if (to === people.sheet) {
      rowError = { id: person.id, message: 'A person cannot be transferred to this sheet.' };
      return;
    }
    transferring.add(person.id);
    try {
      await transferPerson(person.id, to);
      delete transferTargets[person.id];
    } catch (e) {
      rowError = {
        id: person.id,
        message: e instanceof HttpError && e.status === 409
          ? 'Only a steward can transfer a person who is not retired, to another sheet without their contact (a name or alias there must belong to one person, not retired, to merge into).'
          : 'Could not transfer the person.',
      };
    } finally {
      transferring.delete(person.id);
    }
  }

  async function transferUndo(person: Person): Promise<void> {
    if (transferring.has(person.id)) return;
    rowError = null;
    patronError = null;
    transferring.add(person.id);
    try {
      await undoTransfer(person.id);
    } catch (e) {
      rowError = {
        id: person.id,
        message: e instanceof HttpError && e.status === 409
          ? 'Only a steward can undo a transfer, on the day the person arrived by it.'
          : 'Could not undo the transfer.',
      };
    } finally {
      transferring.delete(person.id);
    }
  }

  // The retire date typed on each row; blank is the sheet's today.
  let retireDates = $state<Record<number, string>>({});

  /** Downloads every person, retired ones included, in list order, as a CSV file. */
  function exportPeople(): void {
    const lines = [['name', 'grade', 'retired-from', 'due-total']];
    for (const person of people.list) {
      lines.push([person.name, gradeNow(person), person.retiredFrom ?? '', String(personDue(person))]);
    }
    downloadCsv(lines, 'people.csv');
  }

  /** Downloads every claim as a CSV file: people in list order, retired ones included, each
   *  person's claims oldest first, with the figures as the claim rows show them. */
  function exportClaims(): void {
    const lines = [['person', 'number', 'date', 'amount', 'due', 'status', 'period']];
    for (const person of people.list) {
      for (const claim of [...claimsOf(person.id)].reverse()) {
        lines.push([
          person.name,
          claim.number == null ? '' : String(claim.number),
          claim.date,
          claim.amount,
          String(claimDue(claim, person)),
          claim.status,
          periodOf(claim.dueBy)?.name ?? '',
        ]);
      }
    }
    downloadCsv(lines, 'claims.csv');
  }

  /** Downloads each person's period figures as a CSV file: people in list order, periods in the
   *  order added, with the due and carried figures as the period cells of the rows show them. */
  function exportPeriods(): void {
    const lines = [['person', 'period', 'figure', 'carried']];
    for (const person of people.list) {
      for (const period of periods.list) {
        lines.push([person.name, period.name, personPeriodDue(period, person), personPeriodCarried(period, person)]);
      }
    }
    downloadCsv(lines, 'periods.csv');
  }

  /** Downloads the person's statement as a CSV file: each claim of theirs bound by their last
   *  statement, oldest first, with the bound figure as the claim row shows it. */
  function exportStatement(person: Person): void {
    const lines = [['number', 'date', 'amount', 'figure', 'status']];
    for (const claim of [...claimsOf(person.id)].reverse()) {
      if (!isBound(claim)) continue;
      lines.push([
        claim.number == null ? '' : String(claim.number),
        claim.date,
        claim.amount,
        String(claimDue(claim, person)),
        claim.status,
      ]);
    }
    downloadCsv(lines, `statement-${person.name}.csv`);
  }

  /** Downloads the person's row as a CSV file: one line per cell, with the value as the row
   *  shows it. */
  function exportPerson(person: Person): void {
    downloadCsv([
      ['cell', 'value'],
      ['person-name', nameWithGrade(person)],
      ['person-grade', gradeNow(person)],
      ['person-claimed', figure(claimedBy(person.id))],
      ['person-due-total', figure(personDue(person))],
      ['person-statement-count', String(person.statements)],
      ['person-overdue-total', figure(personOverdueTotal(person))],
      ['person-hold', person.held ? 'yes' : 'no'],
      ['person-retired', isRetired(person) ? 'yes' : 'no'],
      ['person-aliases', person.aliases.join(', ')],
      ['person-score', String(personScore(person))],
    ], `person-${person.name}.csv`);
  }

  // The last bulk open's counts; cleared while the next one runs.
  let bulkResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkError = $state('');
  let bulkBusy = false;

  /** Opens every ticked claim that can be opened; the rest are left as they are and counted as refused. */
  async function bulkOpen(): Promise<void> {
    if (bulkBusy) return;
    bulkResult = null;
    bulkError = '';
    const ids = [...claimSelection.ids];
    if (ids.length === 0) {
      bulkError = 'Tick the claims to open.';
      return;
    }
    bulkBusy = true;
    try {
      const { opened, refused } = await bulkOpenClaims(ids);
      claimSelection.ids = [];
      bulkResult = { opened, refused };
    } catch {
      bulkError = 'Could not open the claims.';
    } finally {
      bulkBusy = false;
    }
  }

  // The last bulk settle's counts; cleared while the next one runs.
  let settleResult = $state<{ settled: number; refused: number } | null>(null);
  let settleError = $state('');
  let settleBusy = false;

  /** Settles every ticked claim that can be settled; the rest are left as they are and counted as refused. */
  async function bulkSettle(): Promise<void> {
    if (settleBusy) return;
    settleResult = null;
    settleError = '';
    const ids = [...claimSelection.ids];
    if (ids.length === 0) {
      settleError = 'Tick the claims to settle.';
      return;
    }
    settleBusy = true;
    try {
      const { settled, refused } = await bulkSettleClaims(ids);
      claimSelection.ids = [];
      settleResult = { settled, refused };
    } catch {
      settleError = 'Could not settle the claims.';
    } finally {
      settleBusy = false;
    }
  }

  // The bulk move's person, and the last one's counts; cleared while the next one runs.
  let reassignTo = $state('');
  let reassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let reassignError = $state('');
  let reassignBusy = false;

  /** Moves every ticked claim that can be moved to the chosen person; the rest are left as they are. */
  async function bulkReassign(): Promise<void> {
    if (reassignBusy) return;
    reassignResult = null;
    reassignError = '';
    const ids = [...claimSelection.ids];
    if (ids.length === 0) {
      reassignError = 'Tick the claims to move.';
      return;
    }
    const to = Number(reassignTo);
    if (!reassignTo || !Number.isFinite(to)) {
      reassignError = 'Choose the person to move the claims to.';
      return;
    }
    reassignBusy = true;
    try {
      const { reassigned, refused } = await bulkReassignClaims(ids, to);
      claimSelection.ids = [];
      reassignResult = { reassigned, refused };
    } catch {
      reassignError = 'Could not move the claims.';
    } finally {
      reassignBusy = false;
    }
  }

  // The bulk re-date's date, and the last one's counts; cleared while the next one runs.
  let redateDate = $state('');
  let redateResult = $state<{ redated: number; refused: number } | null>(null);
  let redateError = $state('');
  let redateBusy = false;

  /** Re-dates every ticked claim that can be re-dated to the chosen date; the rest are left as they are. */
  async function bulkRedate(): Promise<void> {
    if (redateBusy) return;
    redateResult = null;
    redateError = '';
    const ids = [...claimSelection.ids];
    if (ids.length === 0) {
      redateError = 'Tick the claims to re-date.';
      return;
    }
    const date = redateDate.trim();
    if (!date) {
      redateError = 'Choose the new date.';
      return;
    }
    redateBusy = true;
    try {
      const { redated, refused } = await bulkRedateClaims(ids, date);
      claimSelection.ids = [];
      redateResult = { redated, refused };
    } catch {
      redateError = 'Could not re-date the claims.';
    } finally {
      redateBusy = false;
    }
  }

  // The bulk void's reason, and the last one's counts; cleared while the next one runs.
  let voidReason = $state('');
  let voidResult = $state<{ voided: number; refused: number } | null>(null);
  let voidError = $state('');
  let voidBusy = false;

  /** Voids every ticked claim that can be voided, each as its row's void does; the rest are left as they are. */
  async function bulkVoid(): Promise<void> {
    if (voidBusy) return;
    voidResult = null;
    voidError = '';
    const ids = [...claimSelection.ids];
    if (ids.length === 0) {
      voidError = 'Tick the claims to void.';
      return;
    }
    voidBusy = true;
    try {
      const reason = voidReasons.list.length > 0 ? voidReason : '';
      const { voided, refused } = await bulkVoidClaims(ids, reason);
      claimSelection.ids = [];
      voidResult = { voided, refused };
      if (voided > 0 && reason) void refreshVoidReasons().catch(() => undefined);
    } catch {
      voidError = 'Could not void the claims.';
    } finally {
      voidBusy = false;
    }
  }

  // The bulk grade's choices, and the last one's count (cleared while the next one runs).
  let bulkGradeChoice = $state<Grade>('A');
  let bulkGradeFrom = $state('');
  let gradedCount = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGradeBusy = false;

  /** Gives every ticked person the chosen grade from the from-date (blank: the sheet's today). */
  async function bulkGrade(): Promise<void> {
    if (bulkGradeBusy) return;
    gradedCount = null;
    bulkGradeError = '';
    bulkRetireError = '';
    bulkHoldError = '';
    rowError = null;
    patronError = null;
    const ids = [...personSelection.ids];
    if (ids.length === 0) {
      bulkGradeError = 'Tick the people to grade.';
      return;
    }
    const from = bulkGradeFrom.trim();
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      bulkGradeError = 'Type a from-date (yyyy-mm-dd), or leave it blank for today.';
      return;
    }
    bulkGradeBusy = true;
    try {
      gradedCount = await bulkGradePeople(ids, bulkGradeChoice, from);
      personSelection.ids = [];
      bulkGradeFrom = '';
    } catch {
      bulkGradeError = 'Could not grade the people.';
    } finally {
      bulkGradeBusy = false;
    }
  }

  // The bulk retire's date, and the last one's count (cleared while the next one runs).
  let bulkRetireDate = $state('');
  let retiredCount = $state<number | null>(null);
  let bulkRetireError = $state('');
  let bulkRetireBusy = false;

  /** Retires every ticked person from the date (blank: the sheet's today). */
  async function bulkRetire(): Promise<void> {
    if (bulkRetireBusy) return;
    retiredCount = null;
    bulkRetireError = '';
    bulkGradeError = '';
    bulkHoldError = '';
    rowError = null;
    patronError = null;
    const ids = [...personSelection.ids];
    if (ids.length === 0) {
      bulkRetireError = 'Tick the people to retire.';
      return;
    }
    const date = bulkRetireDate.trim();
    if (date && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      bulkRetireError = 'Type a date (yyyy-mm-dd), or leave it blank for today.';
      return;
    }
    bulkRetireBusy = true;
    try {
      retiredCount = await bulkRetirePeople(ids, date);
      personSelection.ids = [];
      bulkRetireDate = '';
    } catch {
      bulkRetireError = 'Could not retire the people.';
    } finally {
      bulkRetireBusy = false;
    }
  }

  // The bulk hold's dates, and the last one's count (cleared while the next one runs).
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let heldCount = $state<number | null>(null);
  let bulkHoldError = $state('');
  let bulkHoldBusy = false;

  /** Holds every ticked person from the from-date (blank: the sheet's today) to the to-date (blank: open-ended). */
  async function bulkHold(): Promise<void> {
    if (bulkHoldBusy) return;
    heldCount = null;
    bulkHoldError = '';
    bulkGradeError = '';
    bulkRetireError = '';
    rowError = null;
    patronError = null;
    const ids = [...personSelection.ids];
    if (ids.length === 0) {
      bulkHoldError = 'Tick the people to hold.';
      return;
    }
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    if ((from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      bulkHoldError = 'Type dates as yyyy-mm-dd, or leave them blank.';
      return;
    }
    bulkHoldBusy = true;
    try {
      heldCount = await bulkHoldPeople(ids, from, to);
      personSelection.ids = [];
      bulkHoldFrom = '';
      bulkHoldTo = '';
    } catch {
      bulkHoldError = 'Could not hold the people.';
    } finally {
      bulkHoldBusy = false;
    }
  }

  // Retired people are listed only when "show retired" is on; every total still counts them.
  // A restricted user sees only the people of the crews they lead or belong to (by a person with
  // their name) and that person themselves, and anyone they quick-added since the sheet was
  // loaded; every total still counts everyone.
  const visibleIds = $derived.by((): Set<number> | null => {
    if (roleOf(session.user) !== 'restricted') return null;
    const own = new Set(people.list.filter((p) => p.name.trim() === session.user.trim()).map((p) => p.id));
    const ids = new Set([...own, ...people.quickAdded]);
    for (const crew of crews.list) {
      const inCrew = [crew.lead.personId, ...crew.members.map((m) => m.personId)];
      if (inCrew.some((id) => own.has(id))) for (const id of inCrew) ids.add(id);
    }
    return ids;
  });
  const listed = $derived(
    people.list.filter((p) => (peopleView.showRetired || !isRetired(p)) && (visibleIds === null || visibleIds.has(p.id))),
  );

  // The signed-in user's sort for this screen; only the order the rows are shown in follows it.
  const sortKey = $derived<PeopleSort>(peopleSort.byUser[session.user] ?? 'added');

  function setSortKey(key: PeopleSort): void {
    peopleSort.byUser[session.user] = key;
  }

  /** Compares two people by the sort key; 0 keeps them in list order (the sort is stable). */
  function compareBy(key: PeopleSort, a: Person, b: Person): number {
    if (key === 'name') {
      const x = a.name.trim().toLowerCase();
      const y = b.name.trim().toLowerCase();
      return x < y ? -1 : x > y ? 1 : 0;
    }
    if (key === 'grade') {
      const x = gradeNow(a);
      const y = gradeNow(b);
      return x < y ? -1 : x > y ? 1 : 0;
    }
    if (key === 'due-total') {
      const x = personDueCents(a);
      const y = personDueCents(b);
      if (x === null || y === null) return x === null ? (y === null ? 0 : 1) : -1;
      return x < y ? -1 : x > y ? 1 : 0;
    }
    return 0;
  }

  const shown = $derived(sortKey === 'added' ? listed : [...listed].sort((a, b) => compareBy(sortKey, a, b)));

  // The grade chosen on each row (unset: the grade the row shows), and rows whose save is waiting.
  let inlineGrades = $state<Record<number, Grade>>({});
  const grading = new Set<number>();

  async function saveInlineGrade(person: Person): Promise<void> {
    if (grading.has(person.id)) return;
    rowError = null;
    patronError = null;
    grading.add(person.id);
    try {
      await gradePerson(person.id, inlineGrades[person.id] ?? gradeNow(person));
      delete inlineGrades[person.id];
    } catch {
      rowError = { id: person.id, message: 'Could not save the grade.' };
    } finally {
      grading.delete(person.id);
    }
  }

  async function unretire(person: Person): Promise<void> {
    if (retiring.has(person.id)) return;
    rowError = null;
    patronError = null;
    retiring.add(person.id);
    try {
      await unretirePerson(person.id);
    } catch {
      rowError = { id: person.id, message: 'Only a retired person can be unretired.' };
    } finally {
      retiring.delete(person.id);
    }
  }

  async function retire(person: Person): Promise<void> {
    if (retiring.has(person.id)) return;
    rowError = null;
    patronError = null;
    const date = (retireDates[person.id] ?? '').trim();
    if (date && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      rowError = { id: person.id, message: 'Type a date (yyyy-mm-dd), or leave it blank for today.' };
      return;
    }
    retiring.add(person.id);
    try {
      await retirePerson(person.id, date);
      retireDates[person.id] = '';
    } catch {
      rowError = { id: person.id, message: 'Could not retire the person.' };
    } finally {
      retiring.delete(person.id);
    }
  }

  // People whose move is waiting for its answer: another press meanwhile is ignored.
  const moving = new Set<number>();

  async function move(person: Person, direction: 'up' | 'down'): Promise<void> {
    if (moving.has(person.id)) return;
    rowError = null;
    patronError = null;
    moving.add(person.id);
    try {
      await movePerson(person.id, direction);
    } catch {
      rowError = {
        id: person.id,
        message: direction === 'up' ? 'The top row cannot move up.' : 'The bottom row cannot move down.',
      };
    } finally {
      moving.delete(person.id);
    }
  }

  async function hold(person: Person): Promise<void> {
    if (holding.has(person.id)) return;
    rowError = null;
    patronError = null;
    holding.add(person.id);
    try {
      await holdPerson(person.id, holdFroms[person.id] ?? '', holdTos[person.id] ?? '');
      holdFroms[person.id] = '';
      holdTos[person.id] = '';
    } catch {
      rowError = { id: person.id, message: 'Could not hold the person.' };
    } finally {
      holding.delete(person.id);
    }
  }

  async function flag(person: Person): Promise<void> {
    if (flagging.has(person.id)) return;
    rowError = null;
    patronError = null;
    const reason = (flagReasons[person.id] ?? '').trim();
    const until = (flagUntils[person.id] ?? '').trim();
    if (reason === '') {
      rowError = { id: person.id, message: 'Type a reason for the flag.' };
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(until)) {
      rowError = { id: person.id, message: 'Type the date the flag runs until (yyyy-mm-dd).' };
      return;
    }
    flagging.add(person.id);
    try {
      await flagPerson(person.id, reason, until);
      flagReasons[person.id] = '';
      flagUntils[person.id] = '';
    } catch (e) {
      rowError = {
        id: person.id,
        message: e instanceof HttpError && e.status === 409 ? 'Only a steward can flag a person.' : 'Could not flag the person.',
      };
    } finally {
      flagging.delete(person.id);
    }
  }

  async function saveApprover(person: Person): Promise<void> {
    if (approving.has(person.id)) return;
    rowError = null;
    patronError = null;
    approving.add(person.id);
    try {
      await setApprover(person.id, (approverInputs[person.id] ?? '').trim());
      approverInputs[person.id] = '';
    } catch {
      rowError = { id: person.id, message: 'Could not set the approver.' };
    } finally {
      approving.delete(person.id);
    }
  }

  async function toggleWatch(person: Person): Promise<void> {
    if (watching.has(person.id)) return;
    rowError = null;
    patronError = null;
    watching.add(person.id);
    try {
      await watchPerson(person.id, !isWatched(person));
    } catch {
      rowError = { id: person.id, message: 'Could not change watching the person.' };
    } finally {
      watching.delete(person.id);
    }
  }

  async function statement(person: Person): Promise<void> {
    if (stating.has(person.id)) return;
    rowError = null;
    patronError = null;
    stating.add(person.id);
    // The as-of date typed goes with this press only, taken or refused.
    const asOf = (statementDates[person.id] ?? '').trim();
    statementDates[person.id] = '';
    try {
      await takeStatement(person.id, asOf);
    } catch {
      rowError = { id: person.id, message: 'Could not take the statement.' };
    } finally {
      stating.delete(person.id);
    }
  }

  async function unstate(person: Person): Promise<void> {
    if (stating.has(person.id)) return;
    rowError = null;
    patronError = null;
    stating.add(person.id);
    try {
      await cancelStatement(person.id);
    } catch {
      rowError = { id: person.id, message: 'Could not cancel the statement.' };
    } finally {
      stating.delete(person.id);
    }
  }

  function reset(): void {
    name = '';
    grade = 'A';
    gradeFrom = '';
    terms = '';
    termsFrom = '';
    contact = '';
    tags = '';
    editingId = null;
  }

  function openEditor(person: Person): void {
    error = '';
    if (rowError?.id === person.id) rowError = null;
    editingId = person.id;
    editingVersion = person.version;
    name = person.name;
    grade = gradeNow(person);
    gradeFrom = '';
    terms = person.terms === null ? '' : String(person.terms);
    termsFrom = '';
    contact = person.contact ?? '';
    tags = personTagsOf(person).join(', ');
  }

  function cancel(): void {
    error = '';
    reset();
  }

  /** Shows why the form refused. A refused save closes the editor (nothing is stored), so the form
   *  is ready to add a person again; a refused add keeps what was typed. */
  function refuse(message: string): void {
    if (editingId !== null) reset();
    error = message;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const trimmed = name.trim();
    if (!trimmed) {
      refuse('Type a name for the person.');
      return;
    }
    const key = trimmed.toLowerCase();
    if (
      people.list.some(
        (p) =>
          (p.id !== editingId && p.name.trim().toLowerCase() === key) ||
          p.aliases.some((alias) => alias.trim().toLowerCase() === key),
      )
    ) {
      refuse('That name is already in use on this sheet.');
      return;
    }
    const from = gradeFrom.trim();
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      refuse('Type a from-date (yyyy-mm-dd), or leave it blank for today.');
      return;
    }
    const ownTermsFrom = termsFrom.trim();
    if (ownTermsFrom && !/^\d{4}-\d{2}-\d{2}$/.test(ownTermsFrom)) {
      refuse('Type a terms from-date (yyyy-mm-dd), or leave it blank for the beginning of time.');
      return;
    }
    const ownTerms = terms.trim();
    if (!GRADE_TERMS.test(ownTerms)) {
      refuse('Type the terms as a whole number of days, or leave them blank for none.');
      return;
    }
    // A contact already on the sheet is refused by the server, which also tells a stale editor first.
    const ownContact = contact.trim().toLowerCase();
    busy = true;
    try {
      if (editingId === null) await addPerson(trimmed, grade, ownTerms, ownContact, tags.trim(), ownTermsFrom);
      else await updatePerson(editingId, trimmed, grade, from, ownTerms, ownContact, tags.trim(), editingVersion, ownTermsFrom);
      reset();
    } catch (e) {
      if (e instanceof StaleEdit) {
        // Show what is stored now; saving again saves over these values.
        editingVersion = e.current.version;
        name = e.current.name;
        grade = gradeNow(e.current);
        terms = e.current.terms === null ? '' : String(e.current.terms);
        contact = e.current.contact ?? '';
        tags = personTagsOf(e.current).join(', ');
        error = 'Someone else saved this person meanwhile; the form now shows their values.';
        return;
      }
      refuse(e instanceof HttpError && e.status === 409
        ? /contact/i.test(String((e.body as { title?: string } | null)?.title ?? ''))
          ? 'That contact is already in use on this sheet.'
          : 'That name is already in use on this sheet.'
        : editingId === null ? 'Could not add the person.' : 'Could not save the person.');
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="people">
  <h2>People</h2>

  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Grade from
      <input type="date" data-testid="person-form-grade-from" bind:value={gradeFrom} oninput={() => (error = '')} />
    </label>
    <label>
      Terms (days)
      <input data-testid="person-form-terms" inputmode="numeric" bind:value={terms} oninput={() => (error = '')} />
    </label>
    <label>
      Terms from
      <input type="date" data-testid="person-form-terms-from" bind:value={termsFrom} oninput={() => (error = '')} />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" bind:value={contact} oninput={() => (error = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" bind:value={tags} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit">{editingId === null ? 'Add person' : 'Save'}</button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={cancel}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>

  <QuickAdd />
  <ImportPeople />
  <PasteClaims />

  <label>
    <input type="checkbox" data-testid="show-retired" bind:checked={peopleView.showRetired} />
    Show retired
  </label>
  <label>
    Sort by
    <select
      data-testid="sort-by"
      value={sortKey}
      onchange={(e) => setSortKey((e.currentTarget as HTMLSelectElement).value as PeopleSort)}
    >
      {#each PEOPLE_SORTS as key (key)}<option value={key}>{key}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export period figures</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>

  <div data-testid="bulk-open-bar">
    <button type="button" data-testid="bulk-open" onclick={bulkOpen}>Open selected claims</button>
    {#if bulkResult}
      <span>Opened <strong data-testid="bulk-opened">{bulkResult.opened}</strong>,
        refused <strong data-testid="bulk-refused">{bulkResult.refused}</strong></span>
    {/if}
    {#if bulkError}<p data-testid="bulk-open-error" role="alert">{bulkError}</p>{/if}
  </div>

  <div data-testid="bulk-settle-bar">
    <button type="button" data-testid="bulk-settle" onclick={bulkSettle}>Settle selected claims</button>
    <span>Last batch <strong data-testid="bulk-settle-batch">{claims.lastBatch || ''}</strong></span>
    {#if settleResult}
      <span>Settled <strong data-testid="bulk-settled">{settleResult.settled}</strong>,
        refused <strong data-testid="bulk-settle-refused">{settleResult.refused}</strong></span>
    {/if}
    {#if settleError}<p data-testid="bulk-settle-error" role="alert">{settleError}</p>{/if}
  </div>

  <div data-testid="bulk-reassign-bar">
    <select
      data-testid="bulk-reassign-to"
      aria-label="Move selected claims to"
      bind:value={reassignTo}
      onchange={() => (reassignError = '')}
    >
      <option value="">Move to…</option>
      {#each people.list as person (person.id)}
        <option value={String(person.id)}>{person.name}</option>
      {/each}
    </select>
    <button type="button" data-testid="bulk-reassign" onclick={bulkReassign}>Move selected claims</button>
    {#if reassignResult}
      <span>Moved <strong data-testid="bulk-reassigned">{reassignResult.reassigned}</strong>,
        refused <strong data-testid="bulk-reassign-refused">{reassignResult.refused}</strong></span>
    {/if}
    {#if reassignError}<p data-testid="bulk-reassign-error" role="alert">{reassignError}</p>{/if}
  </div>

  <div data-testid="bulk-redate-bar">
    <input
      type="date"
      data-testid="bulk-redate-date"
      aria-label="Re-date selected claims to"
      bind:value={redateDate}
      oninput={() => (redateError = '')}
    />
    <button type="button" data-testid="bulk-redate" onclick={bulkRedate}>Re-date selected claims</button>
    {#if redateResult}
      <span>Re-dated <strong data-testid="bulk-redated">{redateResult.redated}</strong>,
        refused <strong data-testid="bulk-redate-refused">{redateResult.refused}</strong></span>
    {/if}
    {#if redateError}<p data-testid="bulk-redate-error" role="alert">{redateError}</p>{/if}
  </div>

  <div data-testid="bulk-void-bar">
    {#if voidReasons.list.length > 0}
      <select
        data-testid="bulk-void-reason"
        aria-label="Reason for voiding selected claims"
        bind:value={voidReason}
        onchange={() => (voidError = '')}
      >
        <option value="">Reason…</option>
        {#each voidReasons.list as r (r.reason)}
          <option value={r.reason}>{r.reason}</option>
        {/each}
      </select>
    {/if}
    <button type="button" data-testid="bulk-void" onclick={bulkVoid}>Void selected claims</button>
    {#if voidResult}
      <span>Voided <strong data-testid="bulk-voided">{voidResult.voided}</strong>,
        refused <strong data-testid="bulk-void-refused">{voidResult.refused}</strong></span>
    {/if}
    {#if voidError}<p data-testid="bulk-void-error" role="alert">{voidError}</p>{/if}
  </div>

  <div data-testid="bulk-grade-bar">
    <label>
      Grade selected
      <select data-testid="bulk-grade" bind:value={bulkGradeChoice} onchange={() => (bulkGradeError = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      From
      <input type="date" data-testid="bulk-grade-from" bind:value={bulkGradeFrom} oninput={() => (bulkGradeError = '')} />
    </label>
    <button type="button" data-testid="bulk-grade-apply" onclick={bulkGrade}>Grade selected people</button>
    {#if gradedCount !== null}
      <span>Changed <strong data-testid="bulk-graded">{gradedCount}</strong></span>
    {/if}
    {#if bulkGradeError}<p data-testid="person-error" role="alert">{bulkGradeError}</p>{/if}
  </div>

  <div data-testid="bulk-retire-bar">
    <label>
      Retire selected from
      <input type="date" data-testid="bulk-retire-date" bind:value={bulkRetireDate} oninput={() => (bulkRetireError = '')} />
    </label>
    <button type="button" data-testid="bulk-retire" onclick={bulkRetire}>Retire selected people</button>
    {#if retiredCount !== null}
      <span>Retired <strong data-testid="bulk-retired">{retiredCount}</strong></span>
    {/if}
    {#if bulkRetireError}<p data-testid="person-error" role="alert">{bulkRetireError}</p>{/if}
  </div>

  <div data-testid="bulk-hold-bar">
    <label>
      Hold selected from
      <input type="date" data-testid="bulk-hold-from" bind:value={bulkHoldFrom} oninput={() => (bulkHoldError = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="bulk-hold-to" bind:value={bulkHoldTo} oninput={() => (bulkHoldError = '')} />
    </label>
    <button type="button" data-testid="bulk-hold" onclick={bulkHold}>Hold selected people</button>
    {#if heldCount !== null}
      <span>Held <strong data-testid="bulk-held">{heldCount}</strong></span>
    {/if}
    {#if bulkHoldError}<p data-testid="person-error" role="alert">{bulkHoldError}</p>{/if}
  </div>

  <table data-testid="people-list">
    <thead><tr><th></th><th>Name</th>{#if showsColumn('aliases')}<th>Aliases</th>{/if}<th>Clashing</th><th>From sheet</th><th>Grade</th><th>Change grade</th>{#if showsColumn('terms')}<th>Terms</th>{/if}{#if showsColumn('contact')}<th>Contact</th>{/if}<th>Tags</th>{#if showsColumn('claimed')}<th>Claimed</th>{/if}{#if showsColumn('due-total')}<th>Due</th>{/if}{#if showsColumn('excess')}<th>Excess</th>{/if}{#if showsColumn('overdue-count')}<th>Overdue</th>{/if}{#if showsColumn('overdue-total')}<th>Overdue total</th>{/if}<th>Aged 0–30</th><th>Aged 31–60</th><th>Aged 61+</th>{#if showsColumn('statement-count')}<th>Statements</th>{/if}{#if showsColumn('stated-total')}<th>Last stated</th>{/if}{#if showsColumn('statement-date')}<th>Stated on</th>{/if}<th>Statements taken</th>{#if showsColumn('retired')}<th>Retired</th>{/if}<th>Retired from</th><th>Past retirements</th><th>Timeline</th><th>Snapshots</th>{#if showsColumn('hold')}<th>Held</th>{/if}<th>Active</th><th>Open claims</th><th>Settled claims</th><th>Watched</th><th>Flag</th><th>Approver</th>{#if showsColumn('patrons')}<th>Patrons</th>{/if}{#if showsColumn('backing')}<th>Backing</th>{/if}<th>Settled total</th><th>Score</th><th>Band</th><th>Open total</th><th>Cut total</th>{#each periods.list as p (p.name)}<th>{p.name} due</th><th>{p.name} carried</th>{/each}<th></th><th>Plans</th><th>Claims</th></tr></thead>
    <tbody>
      {#each shown as person (person.id)}
        <tr data-testid="person-row-{person.id}">
          <td>
            <input
              type="checkbox"
              data-testid="person-select"
              aria-label="Select {person.name}"
              checked={personSelection.ids.includes(person.id)}
              onchange={(e) => setPersonSelected(person.id, e.currentTarget.checked)}
            />
          </td>
          <td data-testid="person-name">{nameWithGrade(person)}</td>
          {#if showsColumn('aliases')}<td data-testid="person-aliases">{person.aliases.join(', ')}</td>{/if}
          <td data-testid="person-clashing">{person.clashing ? 'yes' : 'no'}</td>
          <td data-testid="person-origin">{person.origin ?? ''}</td>
          <td data-testid="person-grade">{gradeNow(person)}</td>
          <td>
            <select
              data-testid="person-inline-grade"
              aria-label="Grade"
              value={inlineGrades[person.id] ?? gradeNow(person)}
              onchange={(e) => {
                inlineGrades[person.id] = e.currentTarget.value as Grade;
                if (rowError?.id === person.id) rowError = null;
              }}
            >
              {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
            </select>
            <button type="button" data-testid="person-inline-grade-save" onclick={() => saveInlineGrade(person)}>Save grade</button>
          </td>
          {#if showsColumn('terms')}<td data-testid="person-terms">{person.terms ?? ''}</td>{/if}
          {#if showsColumn('contact')}<td data-testid="person-contact">{person.contact ?? ''}</td>{/if}
          <td data-testid="person-tags">{personTagsOf(person).join(', ')}</td>
          {#if showsColumn('claimed')}<td data-testid="person-claimed">{figure(claimedBy(person.id))}</td>{/if}
          {#if showsColumn('due-total')}<td data-testid="person-due-total">{figure(personDue(person))}</td>{/if}
          {#if showsColumn('excess')}<td data-testid="person-excess">{figure(personExcess(person))}</td>{/if}
          {#if showsColumn('overdue-count')}<td data-testid="person-overdue-count">{personOverdueCount(person)}</td>{/if}
          {#if showsColumn('overdue-total')}<td data-testid="person-overdue-total">{figure(personOverdueTotal(person))}</td>{/if}
          <td data-testid="person-aged-0-30">{figure(personAgedDue(person, '0-30'))}</td>
          <td data-testid="person-aged-31-60">{figure(personAgedDue(person, '31-60'))}</td>
          <td data-testid="person-aged-61">{figure(personAgedDue(person, '61'))}</td>
          {#if showsColumn('statement-count')}<td data-testid="person-statement-count">{person.statements}</td>{/if}
          {#if showsColumn('stated-total')}<td data-testid="person-stated-total">{figure(person.statedTotal ?? '')}</td>{/if}
          {#if showsColumn('statement-date')}<td data-testid="person-statement-date">{person.statedOn ?? ''}</td>{/if}
          <td>
            {#each person.statementLines ?? [] as s, i (i)}
              <div data-testid="person-statement-line-line">{s.on} {figure(s.dueTotal)}</div>
            {/each}
          </td>
          {#if showsColumn('retired')}<td data-testid="person-retired">{isRetired(person) ? 'yes' : 'no'}</td>{/if}
          <td data-testid="person-retired-from">{person.retiredFrom ?? ''}</td>
          <td>
            {#each person.retirements as r, i (i)}
              <div data-testid="person-retirement-line">{r.from} to {r.to}</div>
            {/each}
          </td>
          <td>
            {#each timelineOf(person) as line, i (i)}
              <div data-testid="person-timeline-line">{line}</div>
            {/each}
          </td>
          <td>
            {#each person.snapshots as s, i (i)}
              <div data-testid="person-snapshot-line">{s.day} {s.dueTotal}</div>
            {/each}
          </td>
          {#if showsColumn('hold')}
          <td>
            <span data-testid="person-hold">{person.held ? 'yes' : 'no'}</span>
            {#if person.holds.length > 0}
              <ul>
                {#each person.holds as h, i (i)}
                  <li data-testid="person-hold-line">{h.from} – {h.to ?? 'open'}</li>
                {/each}
              </ul>
            {/if}
          </td>
          {/if}
          <td data-testid="person-active">{isActive(person.id) ? 'yes' : 'no'}</td>
          <td data-testid="person-claims-OPEN-count">{personStatusCount(person.id, 'OPEN')}</td>
          <td data-testid="person-claims-SETTLED-count">{personStatusCount(person.id, 'SETTLED')}</td>
          <td>
            <span data-testid="person-watched">{isWatched(person) ? 'yes' : 'no'}</span>
            <button type="button" data-testid="person-watch" onclick={() => toggleWatch(person)}>
              {isWatched(person) ? 'Unwatch' : 'Watch'}
            </button>
          </td>
          <td>
            <span data-testid="person-flag-shown">{flagReason(person)}</span>
            <input
              data-testid="person-flag-reason"
              aria-label="Flag reason"
              bind:value={flagReasons[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <input
              type="date"
              data-testid="person-flag-until"
              aria-label="Flag until"
              bind:value={flagUntils[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <button type="button" data-testid="person-flag" onclick={() => flag(person)}>Flag</button>
          </td>
          <td>
            <span data-testid="person-approver">{approverOf(person)}</span>
            <input
              data-testid="person-approver-input"
              aria-label="Approver"
              bind:value={approverInputs[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <button type="button" data-testid="person-approver-save" onclick={() => saveApprover(person)}>Set approver</button>
          </td>
          {#if showsColumn('patrons')}<td data-testid="person-patrons">{patronNames(person)}</td>{/if}
          {#if showsColumn('backing')}<td data-testid="person-backing">{figure(personBacking(person, people.list))}</td>{/if}
          <td data-testid="person-settled-total">{figure(personSettledTotal(person))}</td>
          <td data-testid="person-score">{personScore(person)}</td>
          <td data-testid="person-band">{personBand(person)}</td>
          <td data-testid="person-open-total">{figure(personOpenTotal(person))}</td>
          <td data-testid="person-cut-total">{figure(money(cutCents.get(person.id) ?? 0))}</td>
          {#each periods.list as p (p.name)}
            <td data-testid="person-period-{p.name}-due-total">{figure(personPeriodDue(p, person))}</td>
            <td data-testid="person-period-{p.name}-carried">{figure(personPeriodCarried(p, person))}</td>
          {/each}
          <td>
            <select
              data-testid="person-patron-select"
              aria-label="Patron"
              bind:value={patronChoices[person.id]}
              onchange={() => {
                if (patronError?.id === person.id) patronError = null;
              }}
            >
              <option value={undefined}></option>
              {#each people.list.filter((p) => p.id !== person.id) as other (other.id)}
                <option value={other.id}>{other.name}</option>
              {/each}
            </select>
            <button type="button" data-testid="person-patron-add" onclick={() => addPatronTo(person)}>Add patron</button>
            {#if patronError?.id === person.id}
              <p data-testid="person-patron-error" role="alert">{patronError.message}</p>
            {/if}
            <input
              data-testid="person-alias-input"
              aria-label="Alias"
              bind:value={aliasInputs[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <button type="button" data-testid="person-alias-add" onclick={() => addAliasTo(person)}>Add alias</button>
            <select
              data-testid="person-merge-into"
              aria-label="Merge into"
              bind:value={mergeChoices[person.id]}
              onchange={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            >
              <option value={undefined}></option>
              {#each people.list as other (other.id)}
                <option value={other.id}>{other.name}</option>
              {/each}
            </select>
            <button type="button" data-testid="person-merge" onclick={() => mergeInto(person)}>Merge</button>
            <button type="button" data-testid="person-merge-undo" onclick={() => undoMergeInto(person)}>Undo merge</button>
            <input
              data-testid="person-transfer-to"
              aria-label="Transfer to sheet"
              bind:value={transferTargets[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <button type="button" data-testid="person-transfer" onclick={() => transfer(person)}>Transfer</button>
            {#if person.origin}
              <button type="button" data-testid="person-transfer-undo" onclick={() => transferUndo(person)}>Undo transfer</button>
            {/if}
            <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
            <input
              type="date"
              data-testid="person-statement-asof"
              aria-label="Statement as of"
              bind:value={statementDates[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <button type="button" data-testid="person-statement" onclick={() => statement(person)}>Statement</button>
            <button type="button" data-testid="person-unstate" onclick={() => unstate(person)}>Cancel statement</button>
            <button type="button" data-testid="person-export-statement" onclick={() => exportStatement(person)}>Export statement</button>
            <button type="button" data-testid="person-export" onclick={() => exportPerson(person)}>Export row</button>
            <input
              type="date"
              data-testid="person-retire-date"
              aria-label="Retire from"
              bind:value={retireDates[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <button type="button" data-testid="person-retire" onclick={() => retire(person)}>Retire</button>
            <button type="button" data-testid="person-unretire" onclick={() => unretire(person)}>Unretire</button>
            <input
              type="date"
              data-testid="person-hold-from"
              aria-label="Hold from"
              bind:value={holdFroms[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <input
              type="date"
              data-testid="person-hold-to"
              aria-label="Hold to"
              bind:value={holdTos[person.id]}
              oninput={() => {
                if (rowError?.id === person.id) rowError = null;
              }}
            />
            <button type="button" data-testid="person-hold-toggle" onclick={() => hold(person)}>Hold</button>
            <button type="button" data-testid="person-move-up" aria-label="Move up" onclick={() => move(person, 'up')}>Up</button>
            <button type="button" data-testid="person-move-down" aria-label="Move down" onclick={() => move(person, 'down')}>Down</button>
            {#if rowError?.id === person.id}
              <p data-testid="person-error" role="alert">{rowError.message}</p>
            {/if}
          </td>
          <td><PersonPlans {person} /></td>
          <td><PersonClaims {person} /></td>
        </tr>
      {/each}
    </tbody>
    <tfoot>
      <tr>
        <th colspan={9 - hiddenOf(LEAD_COLUMNS)}>Claimed total</th>
        <td data-testid="rollup-claimed-total">{figure(claimedTotal())}</td>
        <td data-testid="rollup-due-total">{figure(sheetDueTotal(people.list))}</td>
        <td></td>
        <td data-testid="rollup-overdue-count">{overdueCount(people.list)}</td>
        <td data-testid="rollup-overdue-total">{figure(sheetOverdueTotal(people.list))}</td>
        <td data-testid="rollup-aged-0-30">{figure(sheetAgedDue(people.list, '0-30'))}</td>
        <td data-testid="rollup-aged-31-60">{figure(sheetAgedDue(people.list, '31-60'))}</td>
        <td data-testid="rollup-aged-61">{figure(sheetAgedDue(people.list, '61'))}</td>
        <td colspan={14 - hiddenOf(MIDDLE_COLUMNS)}></td>
        <td data-testid="rollup-settled-total">{figure(sheetSettledTotal(people.list))}</td>
        <td data-testid="rollup-open-total">{figure(sheetOpenTotal(people.list))}</td>
        <td data-testid="rollup-cut-total">{figure(money(sheetCutCents))}</td>
        <td colspan={3 + 2 * periods.list.length}></td>
      </tr>
    </tfoot>
  </table>
</section>
