<script lang="ts">
  import { figure } from '../locale.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { previewSettled } from '../preview.svelte';
  import { HttpError } from '../api/http';
  import { people, view, loadPeople, addPerson, updatePerson, takeStatement, cancelStatement, retirePerson, unretirePerson, addHold, flagPerson, setApprover, quickAdd, addPatron, watchPerson, movePerson, gradePerson, bulkGrade, bulkRetire, bulkHold, importPeople, addAlias, mergePerson, undoMerge, transferPerson, undoTransfer, personTagsOf, GRADES, SORT_KEYS, type Grade, type Person } from '../people.svelte';
  import { claims, claimedOf, claimedHolds, claimsOf, money, AMOUNT, bulkOpen, bulkSettle, bulkReassign, bulkRedate, bulkVoid, pasteClaims } from '../claims.svelte';
  import { voidReasons, countVoided } from '../voidReasons.svelte';
  import { claimDueCents, gradeOn, NA, rounded, shownName } from '../rates.svelte';
  import { session, shownToday } from '../session.svelte';
  import { crews } from '../crews.svelte';
  import { COLUMNS, columns, setColumn, shows, type Column } from '../columns.svelte';
  import { DAYS } from '../settings.svelte';
  import { treePeople } from '../consolidated.svelte';
  import PersonClaims from './PersonClaims.svelte';
  import PersonPlans from './PersonPlans.svelte';
  import { generatePlans } from '../plans.svelte';
  import { money as cutMoney, personCutCents, sheetCutCents } from '../cuts.svelte';
  import { periodOf, periods, personPeriodDueCents, personPeriodCarriedCents } from '../periods.svelte';
  import { myRole, agedFor, dueTotalOf, sheetAged, excessOf, isActive, overdueFor, recentSettledCents, scoreOf, bandOf, sheetClaimedCents, sheetDueCents, sheetOverdue, sheetSplitTotals, splitTotalsOf, personStatusCount, tagDueTotals, monthDueTotals } from '../totals.svelte';

  const claimedTotal = $derived(sheetClaimedCents());
  const dueTotal = $derived(sheetDueCents());
  const tagTotals = $derived(tagDueTotals());
  const monthTotals = $derived(monthDueTotals());
  const overdue = $derived(sheetOverdue());
  const split = $derived(sheetSplitTotals());
  const sheetAgedTotals = $derived(sheetAged());

  function shownDue(d: number | null): string {
    return d === null ? NA : money(d);
  }

  let editingId = $state<number | null>(null);
  let editingVersion = 0; // the version of the person the editor loaded
  let submitting = false; // a submit is waiting for its answer: a second one is dropped
  let name = $state('');
  let grade = $state<Grade>('A');
  let gradeFrom = $state(''); // an edit only: the date the grade is recorded from; blank is the sheet's today
  let terms = $state(''); // the person's own terms in days; blank is none
  let termsFrom = $state(''); // the date the terms are recorded from; blank is the beginning of time
  let contact = $state(''); // the person's contact; blank is none
  let tags = $state(''); // the person's tags, comma separated; blank is none
  let error = $state('');

  // The person whose last row action (a statement) was refused, and why.
  let rowError = $state<{ id: number; message: string } | null>(null);
  let stating = false; // a statement is waiting for its answer: a second press is dropped
  // The as-of date typed beside each person's statement button: blank takes the statement now. It is
  // cleared once the statement has been answered, so it never carries into the next one.
  let statementAsOf = $state<Record<number, string>>({});

  async function statement(p: Person): Promise<void> {
    if (stating) return;
    rowError = null;
    patronError = null;
    stating = true;
    const asof = statementAsOf[p.id] ?? '';
    try {
      await takeStatement(p.id, asof);
    } catch {
      rowError = { id: p.id, message: asof.trim() ? 'The statement could not be taken as of that date.' : 'The statement could not be taken.' };
    } finally {
      statementAsOf[p.id] = '';
      stating = false;
    }
  }

  async function unstate(p: Person): Promise<void> {
    if (stating) return;
    rowError = null;
    patronError = null;
    stating = true;
    try {
      await cancelStatement(p.id);
    } catch {
      rowError = { id: p.id, message: 'The statement could not be cancelled.' };
    } finally {
      stating = false;
    }
  }

  // The hold dates typed on each person's row: a blank from-date is the sheet's today, a blank
  // to-date leaves the hold open-ended.
  let holdFrom = $state<Record<number, string>>({});
  let holdTo = $state<Record<number, string>>({});
  let holding = false; // a hold is waiting for its answer: a second press is dropped

  async function hold(p: Person): Promise<void> {
    if (holding) return;
    rowError = null;
    patronError = null;
    holding = true;
    try {
      await addHold(p.id, (holdFrom[p.id] ?? '').trim(), (holdTo[p.id] ?? '').trim());
      holdFrom[p.id] = '';
      holdTo[p.id] = '';
    } catch {
      rowError = { id: p.id, message: 'The person could not be put on hold (check its dates).' };
    } finally {
      holding = false;
    }
  }

  // The flag typed on each person's row: a reason and an until date (blank: the sheet's today).
  let flagReason = $state<Record<number, string>>({});
  let flagUntil = $state<Record<number, string>>({});
  let flagging = false; // a flag is waiting for its answer: a second press is dropped

  async function flag(p: Person): Promise<void> {
    if (flagging) return;
    rowError = null;
    patronError = null;
    flagging = true;
    try {
      await flagPerson(p.id, (flagReason[p.id] ?? '').trim(), (flagUntil[p.id] ?? '').trim());
      flagReason[p.id] = '';
      flagUntil[p.id] = '';
    } catch {
      rowError = { id: p.id, message: 'The person could not be flagged (only a steward flags, with a reason).' };
    } finally {
      flagging = false;
    }
  }

  // The approver typed on each person's row.
  let approverText = $state<Record<number, string>>({});
  let savingApprover = false; // an approver is waiting for its answer: a second press is dropped

  async function saveApprover(p: Person): Promise<void> {
    if (savingApprover) return;
    rowError = null;
    patronError = null;
    savingApprover = true;
    try {
      await setApprover(p.id, (approverText[p.id] ?? '').trim());
      approverText[p.id] = '';
    } catch {
      rowError = { id: p.id, message: 'The approver could not be set (type a single user name).' };
    } finally {
      savingApprover = false;
    }
  }

  let watching = $state(false);

  async function watch(p: Person): Promise<void> {
    if (watching) return;
    rowError = null;
    patronError = null;
    watching = true;
    try {
      await watchPerson(p.id, !p.watched);
    } catch {
      rowError = { id: p.id, message: p.watched ? 'The person could not be unwatched.' : 'The person could not be watched.' };
    } finally {
      watching = false;
    }
  }

  function clearRowError(p: Person): void {
    if (rowError?.id === p.id) rowError = null;
  }

  /** The person's patrons, by name, sorted. */
  function patronsOf(p: Person): Person[] {
    return people.list.filter((x) => p.patrons.includes(x.id)).sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
  }

  /** Each patron's share of 100.00, in hundredths, keyed by patron id: 100.00 split equally among the patrons
   *  in the order they were named, each rounded half to even to two decimals, the remainder going to the first-named. */
  function sharesOf(p: Person): Map<number, number> {
    const shares = new Map<number, number>();
    const n = p.patrons.length;
    if (n === 0) return shares;
    const each = rounded(10000, n, 'half-even');
    p.patrons.forEach((id) => shares.set(id, each));
    shares.set(p.patrons[0], 10000 - each * (n - 1));
    return shares;
  }

  /** The patrons cell: each patron as `<name> <share>`, sorted by name. */
  function patronsText(p: Person): string {
    const shares = sharesOf(p);
    return patronsOf(p).map((x) => `${shownName(x)} ${money(shares.get(x.id) ?? 0)}`).join(', ');
  }

  /** The person's backing in cents: over their patrons, each patron's settled figure (SETTLED claims dated within
   *  the 90 days up to and including the sheet's today, each at its frozen due) times their share / 100, added up
   *  and rounded half to even. */
  function backingOf(p: Person): number {
    const shares = sharesOf(p);
    const sum = patronsOf(p).reduce((s, x) => s + recentSettledCents(x) * (shares.get(x.id) ?? 0), 0);
    return rounded(sum, 10000, 'half-even');
  }

  // The patron chosen on each person's row, and the row whose last patron add was refused.
  let patronChoice = $state<Record<number, string>>({});
  let patronError = $state<{ id: number; message: string } | null>(null);
  let patroning = false; // a patron add is waiting for its answer: a second press is dropped

  async function addPatronTo(p: Person): Promise<void> {
    if (patroning) return;
    patronError = null;
    rowError = null;
    const choice = Number(patronChoice[p.id] ?? '');
    if (!choice) {
      patronError = { id: p.id, message: 'Choose a patron.' };
      return;
    }
    if (choice === p.id) {
      patronError = { id: p.id, message: 'A person cannot be their own patron.' };
      return;
    }
    if (p.patrons.includes(choice)) {
      patronError = { id: p.id, message: 'That person is already a patron.' };
      return;
    }
    patroning = true;
    try {
      await addPatron(p.id, choice);
    } catch {
      patronError = { id: p.id, message: 'The patron could not be added.' };
    } finally {
      patroning = false;
    }
  }

  // The person each row would be merged into.
  let mergeChoice = $state<Record<number, string>>({});
  let merging = false; // a merge is waiting for its answer: a second press is dropped

  async function mergeInto(p: Person): Promise<void> {
    if (merging) return;
    rowError = null;
    patronError = null;
    const choice = Number(mergeChoice[p.id] ?? '');
    if (!choice) {
      rowError = { id: p.id, message: 'Choose the person to merge into.' };
      return;
    }
    if (choice === p.id) {
      rowError = { id: p.id, message: 'A person cannot be merged into themselves.' };
      return;
    }
    merging = true;
    try {
      await mergePerson(p.id, choice);
      delete mergeChoice[p.id];
    } catch {
      rowError = { id: p.id, message: 'The person could not be merged (a steward merges two people, neither retired).' };
    } finally {
      merging = false;
    }
  }

  async function mergeUndo(p: Person): Promise<void> {
    if (merging) return;
    rowError = null;
    patronError = null;
    merging = true;
    try {
      await undoMerge(p.id);
    } catch {
      rowError = { id: p.id, message: 'The merge could not be undone (the steward who merged undoes the last merge into a person, on the day it was made).' };
    } finally {
      merging = false;
    }
  }

  // The sheet id typed on each row to transfer the person to.
  let transferTo = $state<Record<number, string>>({});
  let transferring = false; // a transfer is waiting for its answer: a second press is dropped

  async function transfer(p: Person): Promise<void> {
    if (transferring) return;
    rowError = null;
    patronError = null;
    const to = (transferTo[p.id] ?? '').trim();
    if (!to) {
      rowError = { id: p.id, message: 'Type the id of the sheet to transfer to.' };
      return;
    }
    transferring = true;
    try {
      await transferPerson(p.id, to);
      delete transferTo[p.id];
    } catch {
      rowError = { id: p.id, message: 'The person could not be transferred (a steward transfers a person who is not retired, to another sheet without their name, aliases or contact).' };
    } finally {
      transferring = false;
    }
  }

  async function transferUndo(p: Person): Promise<void> {
    if (transferring) return;
    rowError = null;
    patronError = null;
    transferring = true;
    try {
      await undoTransfer(p.id);
    } catch {
      rowError = { id: p.id, message: 'The transfer could not be undone (a steward undoes the transfer that brought a person here, on the day they arrived).' };
    } finally {
      transferring = false;
    }
  }

  // The alias typed on each person's row.
  let aliasText = $state<Record<number, string>>({});
  let aliasing = false; // an alias add is waiting for its answer: a second press is dropped

  async function addAliasTo(p: Person): Promise<void> {
    if (aliasing) return;
    rowError = null;
    patronError = null;
    const alias = (aliasText[p.id] ?? '').trim();
    if (alias === '') {
      rowError = { id: p.id, message: 'Type an alias.' };
      return;
    }
    aliasing = true;
    try {
      await addAlias(p.id, alias);
      aliasText[p.id] = '';
    } catch (e) {
      rowError = { id: p.id, message: e instanceof HttpError && e.status === 409
        ? 'That alias is already a name or alias on this sheet.' : 'The alias could not be added.' };
    } finally {
      aliasing = false;
    }
  }

  // The grade chosen in each person's row select; unset shows the grade they have today.
  let rowGrades = $state<Record<number, Grade>>({});
  let rowGrading = false; // a row grade save is waiting for its answer: a second press is dropped

  async function saveRowGrade(p: Person): Promise<void> {
    if (rowGrading) return;
    rowError = null;
    patronError = null;
    const chosen = rowGrades[p.id] ?? gradeOn(p.grades, session.today);
    rowGrading = true;
    try {
      await gradePerson(p.id, chosen);
      delete rowGrades[p.id];
    } catch {
      rowError = { id: p.id, message: 'The grade could not be saved.' };
    } finally {
      rowGrading = false;
    }
  }

  let moving = false; // a move is waiting for its answer: a second press is dropped

  async function move(p: Person, direction: 'up' | 'down'): Promise<void> {
    if (moving) return;
    rowError = null;
    patronError = null;
    moving = true;
    try {
      await movePerson(p.id, direction);
    } catch {
      rowError = { id: p.id, message: direction === 'up' ? 'The top person cannot move up.' : 'The bottom person cannot move down.' };
    } finally {
      moving = false;
    }
  }

  // The retire date typed on each person's row; blank retires them from the sheet's today.
  let retireDates = $state<Record<number, string>>({});
  let retiring = false; // a retire is waiting for its answer: a second press is dropped

  async function retire(p: Person): Promise<void> {
    if (retiring) return;
    rowError = null;
    patronError = null;
    const date = (retireDates[p.id] ?? '').trim();
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      rowError = { id: p.id, message: 'Type a date as YYYY-MM-DD.' };
      return;
    }
    if (p.retiredFrom !== null) {
      rowError = { id: p.id, message: `This person is already retired from ${p.retiredFrom}.` };
      return;
    }
    retiring = true;
    try {
      await retirePerson(p.id, date);
      retireDates[p.id] = '';
    } catch {
      rowError = { id: p.id, message: 'The person could not be retired.' };
    } finally {
      retiring = false;
    }
  }

  let unretiring = false; // an unretire is waiting for its answer: a second press is dropped

  async function unretire(p: Person): Promise<void> {
    if (unretiring) return;
    rowError = null;
    patronError = null;
    if (p.retiredFrom === null) {
      rowError = { id: p.id, message: 'This person is not retired.' };
      return;
    }
    unretiring = true;
    try {
      await unretirePerson(p.id);
    } catch {
      rowError = { id: p.id, message: 'The person could not be unretired.' };
    } finally {
      unretiring = false;
    }
  }

  /** Download the people as CSV: everyone in list order, retired people included, with the grade
   *  in force today, the retired-from date or nothing, and the due-total as shown. */
  async function exportPeople(): Promise<void> {
    await previewSettled();
    const lines = ['name,grade,retired-from,due-total'];
    for (const p of people.list) {
      lines.push([p.name, gradeOn(p.grades, shownToday()), p.retiredFrom ?? '', shownDue(dueTotalOf(p))].map(csvValue).join(','));
    }
    downloadCsv(`people-${session.sheet ?? 'sheet'}.csv`, lines);
  }

  /** Download the people of the whole tree as CSV: this sheet's people first in list order (as the
   *  people export shows them), then those of the tree's other sheets, sheet by sheet in id order, each in list order. */
  async function exportTree(): Promise<void> {
    await previewSettled();
    const sheet = session.sheet;
    if (sheet === null) return;
    const others = await treePeople(sheet);
    if (session.sheet !== sheet) return;
    const lines = ['sheet,name,grade,due-total'];
    for (const p of people.list) {
      lines.push([sheet, p.name, gradeOn(p.grades, shownToday()), shownDue(dueTotalOf(p))].map(csvValue).join(','));
    }
    for (const p of others) {
      lines.push([p.sheet, p.name, p.grade, p.dueTotal ?? NA].map(csvValue).join(','));
    }
    downloadCsv(`tree-${sheet}.csv`, lines);
  }

  /** Download the claims as CSV: people in list order, retired people included, each person's
   *  claims oldest first, with the number, due and period as the claim's row shows them. */
  async function exportClaims(): Promise<void> {
    await previewSettled();
    const lines = ['person,number,date,amount,due,status,period'];
    for (const p of people.list) {
      for (const c of claimsOf(p.id).slice().reverse()) {
        const d = claimDueCents(c, p.grades);
        lines.push(
          [p.name, c.number ?? '', c.date, c.amount, d === null ? NA : money(d), c.status, periodOf(c.dueBy)?.name ?? '']
            .map(csvValue)
            .join(','),
        );
      }
    }
    downloadCsv(`claims-${session.sheet ?? 'sheet'}.csv`, lines);
  }

  /** Download the period figures as CSV: people in list order, retired people included, and for each
   *  the periods in the order they were added, with the due-total and carried figure as the row shows them. */
  async function exportPeriods(): Promise<void> {
    await previewSettled();
    const lines = ['person,period,figure,carried'];
    const added = periods.list.slice().sort((a, b) => a.id - b.id);
    for (const p of people.list) {
      for (const pd of added) {
        lines.push([p.name, pd.name, money(personPeriodDueCents(p, pd)), money(personPeriodCarriedCents(p, pd))].map(csvValue).join(','));
      }
    }
    downloadCsv(`periods-${session.sheet ?? 'sheet'}.csv`, lines);
  }

  /** Download a person's statement as CSV: their claims bound by their last statement, oldest first,
   *  with the number, date, amount, the bound figure as the claim shows it, and the status. */
  async function exportStatement(p: Person): Promise<void> {
    await previewSettled();
    const lines = ['number,date,amount,figure,status'];
    for (const c of claimsOf(p.id).slice().reverse()) {
      if (!c.stated) continue;
      const d = claimDueCents(c, p.grades);
      lines.push([c.number ?? '', c.date, c.amount, d === null ? NA : money(d), c.status].map(csvValue).join(','));
    }
    downloadCsv(`statement-${session.sheet ?? 'sheet'}-${p.id}.csv`, lines);
  }

  /** Download a person's row as CSV: a `cell,value` line per figure, each value as the row shows it
   *  (worked out the same way even when its column is hidden). */
  async function exportRow(p: Person): Promise<void> {
    clearRowError(p);
    await previewSettled();
    const cells: [string, string][] = [
      ['person-name', shownName(p)],
      ['person-grade', gradeOn(p.grades, shownToday())],
      ['person-claimed', figure(money(claimedOf(p.id, claimedHolds(p))))],
      ['person-due-total', figure(shownDue(dueTotalOf(p)))],
      ['person-statement-count', String(p.statements.count)],
      ['person-overdue-total', figure(money(overdueFor(p).cents))],
      ['person-hold', p.held ? 'yes' : 'no'],
      ['person-retired', p.retiredFrom === null ? 'no' : 'yes'],
      ['person-aliases', (p.aliases ?? []).join(', ')],
      ['person-score', String(scoreOf(p))],
    ];
    const lines = ['cell,value', ...cells.map((c) => c.map(csvValue).join(','))];
    downloadCsv(`person-${session.sheet ?? 'sheet'}-${p.id}.csv`, lines);
  }

  // What the last bulk open did; cleared while one runs, so two presses with the same result are told apart.
  let bulkOpenResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkOpenError = $state('');
  let bulkOpening = false; // a bulk open is waiting for its answer: a second press is dropped

  // How many claims the last generate of the plans made; cleared while one runs, so two presses with the same
  // result are told apart.
  let planGenerated = $state<number | null>(null);
  let planGenerateError = $state('');
  let planGenerating = false; // a generate is waiting for its answer: a second press is dropped

  async function generateFromPlans(): Promise<void> {
    if (planGenerating) return;
    planGenerated = null;
    planGenerateError = '';
    planGenerating = true;
    try {
      planGenerated = await generatePlans();
    } catch {
      planGenerateError = 'The plans could not be generated.';
    } finally {
      planGenerating = false;
    }
  }

  async function openSelected(): Promise<void> {
    if (bulkOpening) return;
    bulkOpenResult = null;
    bulkOpenError = '';
    bulkOpening = true;
    try {
      bulkOpenResult = await bulkOpen();
    } catch {
      bulkOpenError = 'The selected claims could not be opened.';
    } finally {
      bulkOpening = false;
    }
  }

  // What the last bulk settle did; cleared while one runs, so two presses with the same result are told apart.
  let bulkSettleResult = $state<{ settled: number; refused: number } | null>(null);
  let bulkSettleError = $state('');
  let bulkSettling = false; // a bulk settle is waiting for its answer: a second press is dropped

  async function settleSelected(): Promise<void> {
    if (bulkSettling) return;
    bulkSettleResult = null;
    bulkSettleError = '';
    bulkSettling = true;
    try {
      bulkSettleResult = await bulkSettle();
    } catch {
      bulkSettleError = 'The selected claims could not be settled.';
    } finally {
      bulkSettling = false;
    }
  }

  // The bulk move: the person the selected claims move to, and what the last one did; the result is
  // cleared while one runs, so two presses with the same result are told apart.
  let bulkReassignTo = $state('');
  let bulkReassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let bulkReassignError = $state('');
  let bulkReassigning = false; // a bulk move is waiting for its answer: a second press is dropped

  async function reassignSelected(): Promise<void> {
    if (bulkReassigning) return;
    bulkReassignResult = null;
    bulkReassignError = '';
    const to = Number(bulkReassignTo);
    if (!bulkReassignTo || !Number.isInteger(to)) {
      bulkReassignError = 'Choose the person to move the selected claims to.';
      return;
    }
    bulkReassigning = true;
    try {
      bulkReassignResult = await bulkReassign(to);
    } catch {
      bulkReassignError = 'The selected claims could not be moved.';
    } finally {
      bulkReassigning = false;
    }
  }

  // The bulk void: the void reason chosen (while the sheet has void reasons), and what the last one did; the
  // result is cleared while one runs, so two presses with the same result are told apart.
  let bulkVoidReason = $state('');
  let bulkVoidResult = $state<{ voided: number; refused: number } | null>(null);
  let bulkVoidError = $state('');
  let bulkVoiding = false; // a bulk void is waiting for its answer: a second press is dropped

  async function voidSelected(): Promise<void> {
    if (bulkVoiding) return;
    bulkVoidResult = null;
    bulkVoidError = '';
    const reason = voidReasons.list.some((v) => v.reason === bulkVoidReason) ? bulkVoidReason : '';
    bulkVoiding = true;
    try {
      const r = await bulkVoid(reason);
      if (reason !== '') for (let i = 0; i < r.voided; i++) countVoided(reason);
      if (r.voided > 0) bulkVoidReason = ''; // as the row's void, a reason used is not kept for the next
      bulkVoidResult = r;
    } catch {
      bulkVoidError = 'The selected claims could not be voided.';
    } finally {
      bulkVoiding = false;
    }
  }

  // The bulk re-date: the new date for the selected claims, and what the last one did; the result is
  // cleared while one runs, so two presses with the same result are told apart.
  let bulkRedateDate = $state('');
  let bulkRedateResult = $state<{ redated: number; refused: number } | null>(null);
  let bulkRedateError = $state('');
  let bulkRedating = false; // a bulk re-date is waiting for its answer: a second press is dropped

  async function redateSelected(): Promise<void> {
    if (bulkRedating) return;
    bulkRedateResult = null;
    bulkRedateError = '';
    const date = bulkRedateDate.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      bulkRedateError = 'Pick the new date for the selected claims.';
      return;
    }
    bulkRedating = true;
    try {
      bulkRedateResult = await bulkRedate(date);
    } catch {
      bulkRedateError = 'The selected claims could not be re-dated.';
    } finally {
      bulkRedating = false;
    }
  }

  // The people selected for a bulk grade, by id; cleared once a bulk grade goes through or another sheet loads.
  let selectedPeople = $state<Record<number, boolean>>({});
  let selectedSheet: string | null = null;
  $effect(() => {
    if (people.sheet !== selectedSheet) {
      selectedSheet = people.sheet;
      selectedPeople = {};
    }
  });

  // The bulk grade bar: a grade, a from-date (blank: the sheet's today), and how many the last one changed;
  // the count is cleared while one runs, so two presses with the same result are told apart.
  let bulkGradeValue = $state<Grade>('A');
  let bulkGradeFrom = $state('');
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGrading = false; // a bulk grade is waiting for its answer: a second press is dropped

  // The import box: pasted lines of name,grade[,terms[,contact]], all imported or none, and how many the
  // last import added and updated; the count is cleared while one runs, so two presses with the same result are told apart.
  let importText = $state('');
  let importResult = $state<{ added: number; updated: number } | null>(null);
  let importError = $state('');
  let importing = false; // an import is waiting for its answer: a second press is dropped

  async function submitImport(): Promise<void> {
    if (importing) return;
    importResult = null;
    importError = '';
    importing = true;
    try {
      importResult = await importPeople(importText);
    } catch {
      importError = 'Those people could not be imported: check every line (nothing was imported).';
    } finally {
      importing = false;
    }
  }

  async function gradeSelected(): Promise<void> {
    if (bulkGrading) return;
    bulkGraded = null;
    bulkGradeError = '';
    rowError = null; // grading acts on the selected rows: an old row error goes
    // the selected people in list order
    const ids = people.list.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    if (ids.length === 0) {
      bulkGradeError = 'Select at least one person.';
      return;
    }
    const from = bulkGradeFrom.trim();
    if (from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      bulkGradeError = 'Type the from-date as YYYY-MM-DD.';
      return;
    }
    bulkGrading = true;
    try {
      bulkGraded = await bulkGrade(ids, bulkGradeValue, from);
      selectedPeople = {};
    } catch {
      bulkGradeError = 'The selected people could not be given that grade.';
    } finally {
      bulkGrading = false;
    }
  }

  // The bulk retire bar: a date (blank: the sheet's today), and how many the last one retired;
  // the count is cleared while one runs, so two presses with the same result are told apart.
  let bulkRetireDate = $state('');
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');
  let bulkRetiring = false; // a bulk retire is waiting for its answer: a second press is dropped

  async function retireSelected(): Promise<void> {
    if (bulkRetiring) return;
    bulkRetired = null;
    bulkRetireError = '';
    rowError = null; // retiring acts on the selected rows: an old row error goes
    // the selected people in list order
    const ids = people.list.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    if (ids.length === 0) {
      bulkRetireError = 'Select at least one person.';
      return;
    }
    const date = bulkRetireDate.trim();
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      bulkRetireError = 'Type the retire date as YYYY-MM-DD.';
      return;
    }
    bulkRetiring = true;
    try {
      bulkRetired = await bulkRetire(ids, date);
      selectedPeople = {};
    } catch {
      bulkRetireError = 'The selected people could not be retired.';
    } finally {
      bulkRetiring = false;
    }
  }

  // The bulk hold bar: a from-date (blank: the sheet's today), a to-date (blank: open-ended), and how
  // many the last one held; the count is cleared while one runs, so two presses with the same result are told apart.
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');
  let bulkHolding = false; // a bulk hold is waiting for its answer: a second press is dropped

  async function holdSelected(): Promise<void> {
    if (bulkHolding) return;
    bulkHeld = null;
    bulkHoldError = '';
    rowError = null; // holding acts on the selected rows: an old row error goes
    // the selected people in list order
    const ids = people.list.filter((p) => selectedPeople[p.id]).map((p) => p.id);
    if (ids.length === 0) {
      bulkHoldError = 'Select at least one person.';
      return;
    }
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    if ((from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      bulkHoldError = 'Type the hold dates as YYYY-MM-DD.';
      return;
    }
    bulkHolding = true;
    try {
      bulkHeld = await bulkHold(ids, from, to);
      selectedPeople = {};
    } catch {
      bulkHoldError = 'The selected people could not be put on hold (check the dates).';
    } finally {
      bulkHolding = false;
    }
  }

  // The people the list shows: retired people only when "show retired" is on. Totals count everyone.
  // Sorted as the screen's sort select says; a stable sort, so equal keys keep list order.
  // A restricted user sees only their own person and the people of the crews that person leads or belongs to,
  // and the people they have just quick-added until the list is next re-read.
  const visibleIds = $derived.by((): Set<number> | null => {
    if (myRole() !== 'restricted') return null;
    const me = people.list.find((p) => p.name === session.user);
    const ids = new Set<number>(people.addedHere); // the people just quick-added here show until the list is re-read
    if (!me) return ids;
    ids.add(me.id);
    for (const k of crews.list) {
      const memberIds = k.members.map((m) => m.personId);
      if (k.leadId !== me.id && !memberIds.includes(me.id)) continue;
      if (k.leadId !== null) ids.add(k.leadId);
      for (const id of memberIds) ids.add(id);
    }
    return ids;
  });
  const listedPeople = $derived(visibleIds === null ? people.list : people.list.filter((p) => visibleIds.has(p.id)));
  const shownPeople = $derived(sortPeople(view.showRetired ? listedPeople : listedPeople.filter((p) => p.retiredFrom === null)));

  function compareKeys(a: string | number, b: string | number): number {
    return a < b ? -1 : a > b ? 1 : 0;
  }

  function sortPeople(list: Person[]): Person[] {
    switch (view.sortBy) {
      case 'name': {
        const key = (p: Person) => p.name.trim().toLowerCase();
        return [...list].sort((a, b) => compareKeys(key(a), key(b)));
      }
      case 'grade': {
        const key = (p: Person) => gradeOn(p.grades, shownToday());
        return [...list].sort((a, b) => compareKeys(key(a), key(b)));
      }
      case 'due-total': {
        const dues = new Map(list.map((p) => [p.id, dueTotalOf(p)]));
        return [...list].sort((a, b) => {
          const x = dues.get(a.id) ?? null;
          const y = dues.get(b.id) ?? null;
          if (x === null || y === null) return x === y ? 0 : x === null ? 1 : -1;
          return x - y;
        });
      }
      default:
        return list;
    }
  }

  function openEditor(p: Person): void {
    rowError = null;
    patronError = null;
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeOn(p.grades, session.today);
    gradeFrom = '';
    terms = p.terms ?? '';
    termsFrom = '';
    contact = p.contact ?? '';
    tags = personTagsOf(p).join(', ');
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
    if (submitting) return;
    error = '';
    if (name.trim() === '') {
      error = 'A name is required.';
      return;
    }
    if (editingId !== null && gradeFrom.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(gradeFrom.trim())) {
      error = 'Type the from-date as YYYY-MM-DD.';
      return;
    }
    if (termsFrom.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(termsFrom.trim())) {
      error = 'Type the terms from-date as YYYY-MM-DD.';
      return;
    }
    if (terms.trim() !== '' && !DAYS.test(terms.trim())) {
      // Refused: nothing is saved, the editor closes and the error stays until the form is next used.
      reset();
      error = 'Type the terms as a whole number of days, 0 or more, or leave them blank for none.';
      return;
    }
    submitting = true;
    try {
      if (editingId === null) await addPerson(name, grade, terms.trim(), termsFrom.trim(), contact.trim(), tags);
      else await updatePerson(editingId, editingVersion, name, grade, gradeFrom.trim(), terms.trim(), termsFrom.trim(), contact.trim(), tags);
      reset();
    } catch (e) {
      if (e instanceof HttpError && e.status === 412) await showCurrent();
      else if (e instanceof HttpError && e.status === 409) error = 'That name or contact is already in use on this sheet.';
      else error = editingId === null ? 'The person could not be added.' : 'The person could not be saved.';
    } finally {
      submitting = false;
    }
  }

  // The quick-add bar: a name and an amount make a DRAFT claim (adding the person when new).
  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickBusy = false; // a quick-add is waiting for its answer: a second one is dropped

  async function submitQuick(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickBusy) return;
    quickError = '';
    if (quickName.trim() === '') {
      quickError = 'A name is required.';
      return;
    }
    if (!AMOUNT.test(quickAmount.trim())) {
      quickError = 'The amount must be a number of 0.00 or more with up to two decimals.';
      return;
    }
    quickBusy = true;
    try {
      await quickAdd(quickName, quickAmount.trim());
      quickName = '';
      quickAmount = '';
    } catch (e) {
      quickError = e instanceof HttpError && e.status === 409
        ? 'The claim could not be added: its due-by is in a closed period, or the name is in use.'
        : 'The claim could not be added.';
    } finally {
      quickBusy = false;
    }
  }

  // The paste box: lines of name,amount,date,note make (or update a matching DRAFT into) OPEN claims, all or none.
  let pasteText = $state('');
  let pasteAdded = $state<number | null>(null);
  let pasteError = $state('');
  let pasting = false; // a paste is waiting for its answer: a second press is dropped

  async function submitPaste(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pasting) return;
    pasteAdded = null;
    pasteError = '';
    if (pasteText.trim() === '') {
      pasteError = 'Paste at least one line of name,amount,date,note.';
      return;
    }
    pasting = true;
    try {
      pasteAdded = await pasteClaims(pasteText);
      pasteText = '';
    } catch {
      pasteError = 'Nothing was added: every line must name a person on the sheet and pass the claim form\'s and the open\'s rules.';
    } finally {
      pasting = false;
    }
  }

  /** Someone else saved the person being edited: re-read the sheet and show their current values. */
  async function showCurrent(): Promise<void> {
    const id = editingId;
    const message = 'Someone else has saved this person since you opened it; the form now shows their current values.';
    try {
      if (session.sheet) await loadPeople(session.sheet);
    } catch {
      // the refusal still stands; the form keeps what it had
    }
    const current = people.list.find((p) => p.id === id);
    if (current && editingId === id) openEditor(current);
    error = message;
  }
</script>

<section data-testid="people">
  <h2>People</h2>
  <form data-testid="person-form" onsubmit={submit}>
    <label>Name <input data-testid="person-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    {#if editingId !== null}
      <!-- The first grade applies from the beginning of time; an edit records its grade from this date. -->
      <label>
        Grade from
        <input type="date" data-testid="person-form-grade-from" bind:value={gradeFrom} oninput={() => (error = '')} />
      </label>
    {/if}
    <label>
      Terms (business days)
      <input data-testid="person-form-terms" inputmode="numeric" placeholder="blank: none" bind:value={terms} oninput={() => (error = '')} />
    </label>
    <!-- Blank records the terms from the beginning of time; a date records them from it, keeping the others. -->
    <label>
      Terms from
      <input type="date" data-testid="person-form-terms-from" bind:value={termsFrom} oninput={() => (error = '')} />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" placeholder="blank: none" bind:value={contact} oninput={() => (error = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" placeholder="comma separated" bind:value={tags} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit">{editingId === null ? 'Add person' : 'Save person'}</button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="quick-add" onsubmit={submitQuick}>
    <label>Name <input data-testid="quick-name" bind:value={quickName} oninput={() => (quickError = '')} /></label>
    <label>Amount <input data-testid="quick-amount" bind:value={quickAmount} inputmode="decimal" oninput={() => (quickError = '')} /></label>
    <button type="submit" data-testid="quick-submit">Quick add</button>
    {#if quickError}<p data-testid="quick-error" role="alert">{quickError}</p>{/if}
  </form>

  <form data-testid="paste-form" onsubmit={submitPaste}>
    <label>
      Paste claims (name,amount,date,note per line)
      <textarea data-testid="paste-claims" bind:value={pasteText} rows="4" oninput={() => (pasteError = '')}></textarea>
    </label>
    <button type="submit" data-testid="paste-submit">Add claims</button>
    {#if pasteAdded !== null}Went through <strong data-testid="paste-added">{pasteAdded}</strong>{/if}
    {#if pasteError}<p data-testid="paste-error" role="alert">{pasteError}</p>{/if}
  </form>

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods CSV</button>
  <button type="button" data-testid="export-tree" onclick={exportTree}>Export tree CSV</button>

  <div data-testid="plan-generate-bar">
    <button type="button" data-testid="plan-generate" onclick={generateFromPlans}>Generate claims from plans</button>
    {#if planGenerated !== null}Made <strong data-testid="plan-generated-count">{planGenerated}</strong>{/if}
    {#if planGenerateError}<p data-testid="plan-generate-error" role="alert">{planGenerateError}</p>{/if}
  </div>

  <div data-testid="bulk-open-bar">
    <button type="button" data-testid="bulk-open" onclick={openSelected}>Open selected claims</button>
    {#if bulkOpenResult}
      Opened <strong data-testid="bulk-opened">{bulkOpenResult.opened}</strong>,
      refused <strong data-testid="bulk-refused">{bulkOpenResult.refused}</strong>
    {/if}
    {#if bulkOpenError}<p data-testid="bulk-open-error" role="alert">{bulkOpenError}</p>{/if}
  </div>

  <div data-testid="bulk-settle-bar">
    <button type="button" data-testid="bulk-settle" onclick={settleSelected}>Settle selected claims</button>
    <span title="Last settle batch">Last batch <strong data-testid="bulk-settle-batch">{claims.lastBatch ?? ''}</strong></span>
    {#if bulkSettleResult}
      Settled <strong data-testid="bulk-settled">{bulkSettleResult.settled}</strong>,
      refused <strong data-testid="bulk-settle-refused">{bulkSettleResult.refused}</strong>
    {/if}
    {#if bulkSettleError}<p data-testid="bulk-settle-error" role="alert">{bulkSettleError}</p>{/if}
  </div>

  <div data-testid="bulk-void-bar">
    {#if voidReasons.list.length > 0}
      <select data-testid="bulk-void-reason" aria-label="Reason to void the selected claims" bind:value={bulkVoidReason}
        onchange={() => (bulkVoidError = '')}>
        <option value="">Choose a reason</option>
        {#each voidReasons.list as v (v.reason)}<option value={v.reason}>{v.reason}</option>{/each}
      </select>
    {/if}
    <button type="button" data-testid="bulk-void" onclick={voidSelected}>Void selected claims</button>
    {#if bulkVoidResult}
      Voided <strong data-testid="bulk-voided">{bulkVoidResult.voided}</strong>,
      refused <strong data-testid="bulk-void-refused">{bulkVoidResult.refused}</strong>
    {/if}
    {#if bulkVoidError}<p data-testid="bulk-void-error" role="alert">{bulkVoidError}</p>{/if}
  </div>

  <div data-testid="bulk-reassign-bar">
    <select data-testid="bulk-reassign-to" aria-label="Move selected claims to" bind:value={bulkReassignTo}
      onchange={() => (bulkReassignError = '')}>
      <option value="">Move to…</option>
      {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="bulk-reassign" onclick={reassignSelected}>Move selected claims</button>
    {#if bulkReassignResult}
      Moved <strong data-testid="bulk-reassigned">{bulkReassignResult.reassigned}</strong>,
      refused <strong data-testid="bulk-reassign-refused">{bulkReassignResult.refused}</strong>
    {/if}
    {#if bulkReassignError}<p data-testid="bulk-reassign-error" role="alert">{bulkReassignError}</p>{/if}
  </div>

  <div data-testid="bulk-redate-bar">
    <label>Re-date to <input type="date" data-testid="bulk-redate-date" bind:value={bulkRedateDate}
      oninput={() => (bulkRedateError = '')} /></label>
    <button type="button" data-testid="bulk-redate" onclick={redateSelected}>Re-date selected claims</button>
    {#if bulkRedateResult}
      Re-dated <strong data-testid="bulk-redated">{bulkRedateResult.redated}</strong>,
      refused <strong data-testid="bulk-redate-refused">{bulkRedateResult.refused}</strong>
    {/if}
    {#if bulkRedateError}<p data-testid="bulk-redate-error" role="alert">{bulkRedateError}</p>{/if}
  </div>

  <div data-testid="import-people-box">
    <label>
      Import people (name,grade,terms,contact per line)
      <textarea data-testid="import-people" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="button" data-testid="import-submit" onclick={submitImport}>Import</button>
    {#if importResult !== null}Added <strong data-testid="import-added">{importResult.added}</strong>,
      updated <strong data-testid="import-updated">{importResult.updated}</strong>{/if}
    {#if importError}<p data-testid="import-error" role="alert">{importError}</p>{/if}
  </div>

  <div data-testid="bulk-grade-bar">
    <label>
      Grade
      <select data-testid="bulk-grade" bind:value={bulkGradeValue} onchange={() => (bulkGradeError = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>From <input type="date" data-testid="bulk-grade-from" bind:value={bulkGradeFrom} oninput={() => (bulkGradeError = '')} /></label>
    <button type="button" data-testid="bulk-grade-apply" onclick={gradeSelected}>Grade selected people</button>
    {#if bulkGraded !== null}Changed <strong data-testid="bulk-graded">{bulkGraded}</strong>{/if}
    {#if bulkGradeError}<p data-testid="person-error" role="alert">{bulkGradeError}</p>{/if}
  </div>

  <div data-testid="bulk-retire-bar">
    <label>Retire from <input type="date" data-testid="bulk-retire-date" bind:value={bulkRetireDate} oninput={() => (bulkRetireError = '')} /></label>
    <button type="button" data-testid="bulk-retire" onclick={retireSelected}>Retire selected people</button>
    {#if bulkRetired !== null}Retired <strong data-testid="bulk-retired">{bulkRetired}</strong>{/if}
    {#if bulkRetireError}<p data-testid="person-error" role="alert">{bulkRetireError}</p>{/if}
  </div>

  <div data-testid="bulk-hold-bar">
    <label>Hold from <input type="date" data-testid="bulk-hold-from" bind:value={bulkHoldFrom} oninput={() => (bulkHoldError = '')} /></label>
    <label>to <input type="date" data-testid="bulk-hold-to" bind:value={bulkHoldTo} oninput={() => (bulkHoldError = '')} /></label>
    <button type="button" data-testid="bulk-hold" onclick={holdSelected}>Hold selected people</button>
    {#if bulkHeld !== null}Held <strong data-testid="bulk-held">{bulkHeld}</strong>{/if}
    {#if bulkHoldError}<p data-testid="person-error" role="alert">{bulkHoldError}</p>{/if}
  </div>

  <label><input type="checkbox" data-testid="show-retired" bind:checked={view.showRetired} /> Show retired</label>
  <label>Sort by
    <select data-testid="sort-by" bind:value={view.sortBy}>
      {#each SORT_KEYS as k (k)}<option value={k}>{k}</option>{/each}
    </select>
  </label>

  <fieldset>
    <legend>Columns</legend>
    {#each COLUMNS as col (col.key)}
      <label><input type="checkbox" data-testid="column-{col.key}" checked={!columns.hidden.includes(col.key)}
        onchange={(e) => setColumn(session.user ?? '', col.key as Column, e.currentTarget.checked).catch(() => undefined)} /> {col.label}</label>
    {/each}
  </fieldset>

  <table data-testid="people-list">
    <thead><tr><th></th><th>Name</th><th>Grade</th>{#if shows('terms')}<th>Terms</th>{/if}{#if shows('contact')}<th>Contact</th>{/if}<th>Tags</th>{#if shows('aliases')}<th>Aliases</th>{/if}<th>From sheet</th><th>Clashing</th>{#if shows('claimed')}<th>Claimed</th>{/if}{#if shows('due-total')}<th>Due</th>{/if}<th>Settled</th><th>Open</th><th>Open claims</th><th>Settled claims</th>{#if shows('excess')}<th>Excess</th>{/if}<th>Cut total</th><th>Score</th><th>Band</th>{#if shows('overdue-count')}<th>Overdue</th>{/if}{#if shows('overdue-total')}<th>Overdue total</th>{/if}<th>Aged 0–30</th><th>Aged 31–60</th><th>Aged 61+</th><th>Periods</th>{#if shows('statement-count')}<th>Statements</th>{/if}{#if shows('stated-total')}<th>Stated</th>{/if}{#if shows('statement-date')}<th>Stated on</th>{/if}<th>Statement lines</th>{#if shows('retired')}<th>Retired</th>{/if}<th>Retired from</th><th>Past retirements</th><th>Snapshots</th><th>Timeline</th>{#if shows('hold')}<th>Hold</th>{/if}<th>Flag</th><th>Approver</th><th>Watched</th><th>Active</th>{#if shows('patrons')}<th>Patrons</th>{/if}{#if shows('backing')}<th>Backing</th>{/if}<th></th><th>Plans</th><th>Claims</th></tr></thead>
    <tbody>
      {#each shownPeople as p (p.id)}
        {@const aged = agedFor(p)}
        {@const own = splitTotalsOf(p)}
        <tr data-testid="person-row-{p.id}">
          <td><input type="checkbox" data-testid="person-select" aria-label="Select {p.name}" bind:checked={selectedPeople[p.id]}
            onchange={() => { bulkGradeError = ''; bulkRetireError = ''; bulkHoldError = ''; }} /></td>
          <td data-testid="person-name" style="white-space: pre">{shownName(p)}</td>
          <td data-testid="person-grade">{gradeOn(p.grades, shownToday())}</td>
          {#if shows('terms')}<td data-testid="person-terms">{p.terms ?? ''}</td>{/if}
          {#if shows('contact')}<td data-testid="person-contact">{p.contact ?? ''}</td>{/if}
          <td data-testid="person-tags">{personTagsOf(p).join(', ')}</td>
          {#if shows('aliases')}<td data-testid="person-aliases">{(p.aliases ?? []).join(', ')}</td>{/if}
          <td data-testid="person-origin">{p.origin ?? ''}</td>
          <td data-testid="person-clashing">{p.clashing ? 'yes' : 'no'}</td>
          {#if shows('claimed')}<td data-testid="person-claimed">{figure(money(claimedOf(p.id, claimedHolds(p))))}</td>{/if}
          {#if shows('due-total')}<td data-testid="person-due-total">{figure(shownDue(dueTotalOf(p)))}</td>{/if}
          <td data-testid="person-settled-total">{figure(money(own.settled))}</td>
          <td data-testid="person-open-total">{figure(money(own.open))}</td>
          <td data-testid="person-claims-OPEN-count">{personStatusCount(p, 'OPEN')}</td>
          <td data-testid="person-claims-SETTLED-count">{personStatusCount(p, 'SETTLED')}</td>
          {#if shows('excess')}<td data-testid="person-excess">{figure(money(excessOf(p)))}</td>{/if}
          <td data-testid="person-cut-total">{figure(cutMoney(personCutCents(p.id)))}</td>
          <td data-testid="person-score">{scoreOf(p)}</td>
          <td data-testid="person-band">{bandOf(p)}</td>
          {#if shows('overdue-count')}<td data-testid="person-overdue-count">{overdueFor(p).count}</td>{/if}
          {#if shows('overdue-total')}<td data-testid="person-overdue-total">{figure(money(overdueFor(p).cents))}</td>{/if}
          <td data-testid="person-aged-0-30">{figure(money(aged.d0to30))}</td>
          <td data-testid="person-aged-31-60">{figure(money(aged.d31to60))}</td>
          <td data-testid="person-aged-61">{figure(money(aged.d61))}</td>
          <td>
            {#each periods.list as pd (pd.id)}
              <div>{pd.name} <span data-testid="person-period-{pd.name}-due-total">{figure(money(personPeriodDueCents(p, pd)))}</span>
                carried <span data-testid="person-period-{pd.name}-carried">{figure(money(personPeriodCarriedCents(p, pd)))}</span></div>
            {/each}
          </td>
          {#if shows('statement-count')}<td data-testid="person-statement-count">{p.statements.count}</td>{/if}
          {#if shows('stated-total')}<td data-testid="person-stated-total">{figure(p.statements.dueTotal ?? '')}</td>{/if}
          {#if shows('statement-date')}<td data-testid="person-statement-date">{p.statements.date ?? ''}</td>{/if}
          <td><ul data-testid="person-statement-lines">
            {#each p.statements.lines ?? [] as line, i (i)}<li data-testid="person-statement-line-line">{line}</li>{/each}
          </ul></td>
          {#if shows('retired')}<td data-testid="person-retired">{p.retiredFrom === null ? 'no' : 'yes'}</td>{/if}
          <td data-testid="person-retired-from">{p.retiredFrom ?? ''}</td>
          <td><ul data-testid="person-retirements">
            {#each p.retirements ?? [] as r, i (i)}<li data-testid="person-retirement-line">{r.from} to {r.to}</li>{/each}
          </ul></td>
          <td><ul data-testid="person-snapshots">
            {#each p.snapshots ?? [] as line, i (i)}<li data-testid="person-snapshot-line">{line}</li>{/each}
          </ul></td>
          <td><ul data-testid="person-timeline">
            {#each p.timeline ?? [] as line, i (i)}<li data-testid="person-timeline-line">{line}</li>{/each}
          </ul></td>
          {#if shows('hold')}<td data-testid="person-hold">{p.held ? 'yes' : 'no'}</td>{/if}
          <td data-testid="person-flag-shown">{p.flag ?? ''}</td>
          <td data-testid="person-approver">{p.approver ?? ''}</td>
          <td data-testid="person-watched">{p.watched ? 'yes' : 'no'}</td>
          <td data-testid="person-active">{isActive(p) ? 'yes' : 'no'}</td>
          {#if shows('patrons')}<td data-testid="person-patrons">{patronsText(p)}</td>{/if}
          {#if shows('backing')}<td data-testid="person-backing">{figure(money(backingOf(p)))}</td>{/if}
          <td>
            <button type="button" data-testid="person-move-up" aria-label="Move {p.name} up" onclick={() => move(p, 'up')}>↑</button>
            <button type="button" data-testid="person-move-down" aria-label="Move {p.name} down" onclick={() => move(p, 'down')}>↓</button>
            <label>Grade
              <select data-testid="person-inline-grade" value={rowGrades[p.id] ?? gradeOn(p.grades, session.today)}
                onchange={(e) => { rowGrades[p.id] = e.currentTarget.value as Grade; clearRowError(p); }}>
                {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
              </select></label>
            <button type="button" data-testid="person-inline-grade-save" onclick={() => saveRowGrade(p)}>Save grade</button>
            <button type="button" data-testid="person-edit-{p.id}" onclick={() => openEditor(p)}>Edit</button>
            <label>Statement as of <input data-testid="person-statement-asof" placeholder="YYYY-MM-DD (blank: now)"
              bind:value={statementAsOf[p.id]} oninput={() => clearRowError(p)} /></label>
            <button type="button" data-testid="person-statement" onclick={() => statement(p)}>Statement</button>
            <button type="button" data-testid="person-unstate" onclick={() => unstate(p)}>Cancel statement</button>
            <button type="button" data-testid="person-export-statement" onclick={() => exportStatement(p)}>Export statement</button>
            <button type="button" data-testid="person-export" onclick={() => exportRow(p)}>Export row</button>
            <button type="button" data-testid="person-watch" onclick={() => watch(p)}>{p.watched ? 'Unwatch' : 'Watch'}</button>
            <ul data-testid="person-holds">
              {#each p.holds as h, i (i)}<li data-testid="person-hold-line">{h.from} – {h.to ?? 'open'}</li>{/each}
            </ul>
            <label>Hold from <input data-testid="person-hold-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={holdFrom[p.id]}
              oninput={() => clearRowError(p)} /></label>
            <label>to <input data-testid="person-hold-to" placeholder="YYYY-MM-DD (blank: open)" bind:value={holdTo[p.id]}
              oninput={() => clearRowError(p)} /></label>
            <button type="button" data-testid="person-hold-toggle" onclick={() => hold(p)}>Hold</button>
            <label>Flag reason <input data-testid="person-flag-reason" bind:value={flagReason[p.id]}
              oninput={() => clearRowError(p)} /></label>
            <label>until <input data-testid="person-flag-until" placeholder="YYYY-MM-DD (blank: today)" bind:value={flagUntil[p.id]}
              oninput={() => clearRowError(p)} /></label>
            <button type="button" data-testid="person-flag" onclick={() => flag(p)}>Flag</button>
            <label>Approver <input data-testid="person-approver-input" placeholder="user name (blank: none)"
              bind:value={approverText[p.id]} oninput={() => clearRowError(p)} /></label>
            <button type="button" data-testid="person-approver-save" onclick={() => saveApprover(p)}>Set approver</button>
            <label>Retire from <input type="date" data-testid="person-retire-date" bind:value={retireDates[p.id]}
              oninput={() => { if (rowError?.id === p.id) rowError = null; }} /></label>
            <button type="button" data-testid="person-retire" onclick={() => retire(p)}>Retire</button>
            <button type="button" data-testid="person-unretire" onclick={() => unretire(p)}>Unretire</button>
            <label>Alias <input data-testid="person-alias-input" bind:value={aliasText[p.id]}
              oninput={() => clearRowError(p)} /></label>
            <button type="button" data-testid="person-alias-add" onclick={() => addAliasTo(p)}>Add alias</button>
            <label>Patron
              <select data-testid="person-patron-select" bind:value={patronChoice[p.id]}
                onchange={() => { if (patronError?.id === p.id) patronError = null; }}>
                <option value="">—</option>
                {#each people.list as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
              </select></label>
            <button type="button" data-testid="person-patron-add" onclick={() => addPatronTo(p)}>Add patron</button>
            <label>Merge into
              <select data-testid="person-merge-into" bind:value={mergeChoice[p.id]} onchange={() => clearRowError(p)}>
                <option value="">—</option>
                {#each people.list as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
              </select></label>
            <button type="button" data-testid="person-merge" onclick={() => mergeInto(p)}>Merge</button>
            <button type="button" data-testid="person-merge-undo" onclick={() => mergeUndo(p)}>Undo merge</button>
            <label>Transfer to sheet
              <input data-testid="person-transfer-to" bind:value={transferTo[p.id]} oninput={() => clearRowError(p)} /></label>
            <button type="button" data-testid="person-transfer" onclick={() => transfer(p)}>Transfer</button>
            <button type="button" data-testid="person-transfer-undo" onclick={() => transferUndo(p)}>Undo transfer</button>
            {#if patronError?.id === p.id}<p data-testid="person-patron-error" role="alert">{patronError.message}</p>{/if}
            {#if rowError?.id === p.id}<p data-testid="person-error" role="alert">{rowError.message}</p>{/if}
          </td>
          <td><PersonPlans personId={p.id} /></td>
          <td><PersonClaims personId={p.id} grades={p.grades} /></td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Claimed total <strong data-testid="rollup-claimed-total">{figure(money(claimedTotal))}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{figure(money(dueTotal))}</strong></p>
  <p>Settled total <strong data-testid="rollup-settled-total">{figure(money(split.settled))}</strong></p>
  <p>Open total <strong data-testid="rollup-open-total">{figure(money(split.open))}</strong></p>
  <p>Cut total <strong data-testid="rollup-cut-total">{figure(cutMoney(sheetCutCents()))}</strong></p>
  <p>Overdue <strong data-testid="rollup-overdue-count">{overdue.count}</strong>,
    overdue total <strong data-testid="rollup-overdue-total">{figure(money(overdue.cents))}</strong></p>
  <p>Aged 0–30 <strong data-testid="rollup-aged-0-30">{figure(money(sheetAgedTotals.d0to30))}</strong>,
    31–60 <strong data-testid="rollup-aged-31-60">{figure(money(sheetAgedTotals.d31to60))}</strong>,
    61+ <strong data-testid="rollup-aged-61">{figure(money(sheetAgedTotals.d61))}</strong></p>
  {#if tagTotals.length > 0}
    <ul data-testid="tag-totals">
      {#each tagTotals as t (t.tag)}
        <li>Tag {t.tag}: due <strong data-testid="tag-{t.tag}-due-total">{figure(money(t.cents))}</strong></li>
      {/each}
    </ul>
  {/if}
  {#if monthTotals.length > 0}
    <ul data-testid="month-totals">
      {#each monthTotals as m (m.month)}
        <li>Month {m.month}: due <strong data-testid="month-{m.month}-due-total">{figure(money(m.cents))}</strong></li>
      {/each}
    </ul>
  {/if}
</section>
