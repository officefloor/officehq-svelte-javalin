<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, quickAdded, shownName, view, COLUMNS, columnShown, setColumnShown, SORT_KEYS, nameKey, GRADES, gradeOn, addPerson, updatePerson, loadPeople, bulkOpen, bulkSettle, timeline, bulkVoid, lastBatch, bulkReassign, bulkRedate, bulkGrade, bulkRetire, bulkHold, unretirePerson, selection, togglePersonSelected, takeStatement, cancelStatement, retirePerson, movePerson, holdPerson, flagPerson, setApprover, addPatron, addAlias, mergePerson, undoMerge, transferPerson, undoTransfer, toggleWatch, watchedBy, patronShares, backingCents, retired, active, money, claimedCents, type Person } from '../people.svelte';
  import { claimDue, dueBy, personDue, personExcess, agedCents, overdueClaims, overdueCents, personScore, scoreBand, recentSettledCents, settledCents, openCents } from '../rates.svelte';
  import { session } from '../session.svelte';
  import { settings } from '../settings.svelte';
  import { crewmateIds } from '../crews.svelte';
  import { periods, personPeriodDue, personPeriodCarried, periodOf } from '../periods.svelte';
  import { sheetDueCents, sheetOverdueCents, trimmedSum } from '../totals';
  import { personCutTotal, sheetCutTotal } from '../pools.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { voidReasons } from '../voidReasons.svelte';
  import Claims from './Claims.svelte';
  import QuickAdd from './QuickAdd.svelte';
  import PasteClaims from './PasteClaims.svelte';
  import ImportPeople from './ImportPeople.svelte';
  import Plans from './Plans.svelte';
  import PlanGenerate from './PlanGenerate.svelte';

  let { sheet }: { sheet: string } = $props();

  let editingId = $state<number | null>(null);
  // The version of the person the editor loaded, sent with the save.
  let editingVersion = 0;
  let name = $state('');
  let grade = $state<string>('A');
  // The from-date of the grade a save records (blank: the sheet's today).
  let gradeFrom = $state('');
  // The person's own terms in days (blank: none).
  let terms = $state('');
  // The date the terms apply from (blank: from the beginning of time).
  let termsFrom = $state('');
  // The person's contact (blank: none).
  let contact = $state('');
  // The person's tags, comma separated (blank: none).
  let tags = $state('');
  let error = $state('');
  let saving = $state(false);
  let claimedTotal = $derived(money(people.list.reduce((sum, p) => sum + claimedCents(p), 0)));
  // The sheet's due-total: everyone's due-total added up, skipping those with no rate.
  let dueTotal = $derived(money(sheetDueCents(people.list, session.today)));
  // The sheet's settled-total, open-total and cut total: everyone's added up, trimmed.
  let settledTotal = $derived(money(trimmedSum(people.list.map(settledCents))));
  let openTotal = $derived(money(trimmedSum(people.list.map(openCents))));
  let cutTotal = $derived(sheetCutTotal(people.list.map((p) => p.id)));
  // The sheet's due by age: everyone's age buckets added up, not trimmed by any cap.
  let agedTotal = $derived(people.list.reduce((sum, p) => {
    const a = agedCents(p, session.today);
    return { upTo30: sum.upTo30 + a.upTo30, upTo60: sum.upTo60 + a.upTo60, over60: sum.over60 + a.over60 };
  }, { upTo30: 0, upTo60: 0, over60: 0 }));

  // The sheet's overdue count and overdue-total: everyone's counted overdue claims.
  let overdueCount = $derived(people.list.reduce((n, p) => n + overdueClaims(p, session.today).length, 0));
  let overdueTotal = $derived(money(sheetOverdueCents(people.list, session.today)));

  // Bulk open: the counts of the last press, cleared while the next one runs.
  let bulkResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkError = $state('');
  let bulkOpening = $state(false);

  async function openSelected(): Promise<void> {
    if (bulkOpening) return; // the last press has not answered yet
    bulkResult = null;
    bulkError = '';
    bulkOpening = true;
    try {
      bulkResult = await bulkOpen(sheet);
    } catch (e) {
      bulkError = (e as Error).message;
    } finally {
      bulkOpening = false;
    }
  }

  // Bulk settle: the counts of the last press, cleared while the next one runs.
  let settleResult = $state<{ settled: number; refused: number } | null>(null);
  let settleError = $state('');
  let bulkSettling = $state(false);

  async function settleSelected(): Promise<void> {
    if (bulkSettling) return; // the last press has not answered yet
    settleResult = null;
    settleError = '';
    bulkSettling = true;
    try {
      settleResult = await bulkSettle(sheet);
    } catch (e) {
      settleError = (e as Error).message;
    } finally {
      bulkSettling = false;
    }
  }

  // Bulk void: the reason chosen (blank: none), and the counts of the last press, cleared while
  // the next one runs.
  let voidReason = $state('');
  let voidResult = $state<{ voided: number; refused: number } | null>(null);
  let voidError = $state('');
  let bulkVoiding = $state(false);

  async function voidSelected(): Promise<void> {
    if (bulkVoiding) return; // the last press has not answered yet
    voidResult = null;
    voidError = '';
    bulkVoiding = true;
    try {
      voidResult = await bulkVoid(sheet, voidReasons.list.length > 0 ? voidReason : '');
    } catch (e) {
      voidError = (e as Error).message;
    } finally {
      bulkVoiding = false;
    }
  }

  // Bulk move: the person the ticked claims move to, and the counts of the last press, cleared
  // while the next one runs.
  let reassignTo = $state<number | null>(null);
  let reassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let reassignError = $state('');
  let bulkReassigning = $state(false);

  async function reassignSelected(): Promise<void> {
    if (bulkReassigning) return; // the last press has not answered yet
    reassignResult = null;
    reassignError = '';
    bulkReassigning = true;
    try {
      reassignResult = await bulkReassign(sheet, reassignTo);
    } catch (e) {
      reassignError = (e as Error).message;
    } finally {
      bulkReassigning = false;
    }
  }

  // Bulk re-date: the date the ticked claims take (blank: the sheet's today), and the counts of
  // the last press, cleared while the next one runs.
  let redateDate = $state('');
  let redateResult = $state<{ redated: number; refused: number } | null>(null);
  let redateError = $state('');
  let bulkRedating = $state(false);

  async function redateSelected(): Promise<void> {
    if (bulkRedating) return; // the last press has not answered yet
    redateResult = null;
    redateError = '';
    bulkRedating = true;
    try {
      redateResult = await bulkRedate(sheet, redateDate);
    } catch (e) {
      redateError = (e as Error).message;
    } finally {
      bulkRedating = false;
    }
  }

  // Bulk grade: the grade and from-date (blank: the sheet's today) given to the ticked people, and
  // how many the last press changed, cleared while the next one runs.
  let bulkGradeValue = $state<string>('A');
  let bulkGradeFrom = $state('');
  let gradedCount = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGrading = $state(false);

  async function gradeSelected(): Promise<void> {
    if (bulkGrading) return; // the last press has not answered yet
    gradedCount = null;
    bulkGradeError = '';
    personErrors = {}; // the press is the next action on every row
    bulkGrading = true;
    try {
      gradedCount = await bulkGrade(sheet, bulkGradeValue, bulkGradeFrom);
      bulkGradeFrom = '';
    } catch (e) {
      bulkGradeError = (e as Error).message;
    } finally {
      bulkGrading = false;
    }
  }

  // Bulk retire: the date (blank: the sheet's today) the ticked people are retired from, and how
  // many the last press retired, cleared while the next one runs.
  let bulkRetireDate = $state('');
  let retiredCount = $state<number | null>(null);
  let bulkRetireError = $state('');
  let bulkRetiring = $state(false);

  async function retireSelected(): Promise<void> {
    if (bulkRetiring) return; // the last press has not answered yet
    retiredCount = null;
    bulkRetireError = '';
    personErrors = {}; // the press is the next action on every row
    bulkRetiring = true;
    try {
      retiredCount = await bulkRetire(sheet, bulkRetireDate);
      bulkRetireDate = '';
    } catch (e) {
      bulkRetireError = (e as Error).message;
    } finally {
      bulkRetiring = false;
    }
  }

  // Bulk hold: the from-date (blank: the sheet's today) and to-date (blank: open-ended) of the hold
  // the ticked people get, and how many the last press held, cleared while the next one runs.
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let heldCount = $state<number | null>(null);
  let bulkHoldError = $state('');
  let bulkHolding = $state(false);

  async function holdSelected(): Promise<void> {
    if (bulkHolding) return; // the last press has not answered yet
    heldCount = null;
    bulkHoldError = '';
    personErrors = {}; // the press is the next action on every row
    bulkHolding = true;
    try {
      heldCount = await bulkHold(sheet, bulkHoldFrom, bulkHoldTo);
      bulkHoldFrom = '';
      bulkHoldTo = '';
    } catch (e) {
      bulkHoldError = (e as Error).message;
    } finally {
      bulkHolding = false;
    }
  }

  // Compare two snapshot dates: per person in list order, "<name> <then> <now>", where each figure
  // is the due-total of the SNAPSHOT written when the sheet's today left that date (the latest one
  // when it left it more than once; empty when none), and a blank to-date stands for the due-total now.
  let snapshotFrom = $state('');
  let snapshotTo = $state('');
  let snapshotLines: string[] = $state([]);

  function snapshotDue(p: Person, day: string): string {
    let due = '';
    for (const line of p.snapshotLines ?? []) {
      const at = line.indexOf(' ');
      if (line.slice(0, at) === day) due = line.slice(at + 1);
    }
    return due;
  }

  async function compareSnapshots(): Promise<void> {
    const from = snapshotFrom.trim(), to = snapshotTo.trim();
    snapshotLines = [];
    // The snapshots as the store holds them now: a change of today writes them without reloading people.
    await loadPeople(sheet);
    snapshotLines = people.list.map((p) => {
      const then = from ? snapshotDue(p, from) : '';
      const now = to ? snapshotDue(p, to) : shownDue(personDue(p, session.today));
      return [p.name, then, now].join(' ').trimEnd();
    });
  }

  function shownDue(due: number | null): string {
    return due === null ? 'n/a' : money(due);
  }

  // Download every person, retired included, in list order, with the grade in force today and
  // the due-total as shown.
  function exportPeople(): void {
    const lines = ['name,grade,retired-from,due-total'];
    for (const p of people.list) {
      lines.push([p.name, gradeOn(p, session.today), p.retiredFrom ?? '', shownDue(personDue(p, session.today))]
        .map(csvValue).join(','));
    }
    downloadCsv(lines, `people-${sheet}.csv`);
  }

  // Download every claim: people in list order, retired included, each person's claims oldest
  // first, with the figures as the claim rows show them.
  function exportClaims(): void {
    const lines = ['person,number,date,amount,due,status,period'];
    for (const p of people.list) {
      for (const c of [...p.claims].reverse()) {
        lines.push([p.name, c.number == null ? '' : String(c.number), c.date, c.amount,
          shownDue(claimDue(c, p)), c.status, periodOf(dueBy(c))?.name ?? '']
          .map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `claims-${sheet}.csv`);
  }

  // Download every person's period figures: people in list order, retired included, each with a
  // line per period in the order the periods were added, the figures as the person rows show them.
  function exportPeriods(): void {
    const lines = ['person,period,figure,carried'];
    const added = [...periods.list].sort((a, b) => a.id - b.id);
    for (const p of people.list) {
      for (const pd of added) {
        lines.push([p.name, pd.name, money(personPeriodDue(pd, p)), money(personPeriodCarried(pd, p))]
          .map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `periods-${sheet}.csv`);
  }

  // Download the person's statement: each claim their last statement binds, oldest first, with
  // the bound figure as the claim row shows it.
  function exportStatement(p: Person): void {
    const lines = ['number,date,amount,figure,status'];
    for (const c of [...p.claims].reverse()) {
      if (!c.stated) continue;
      lines.push([c.number ?? '', c.date, c.amount, shownDue(claimDue(c, p)), c.status].map(csvValue).join(','));
    }
    downloadCsv(lines, `statement-${sheet}-${p.id}.csv`);
  }

  // Download the person's row: a line per cell, in a fixed order, each value as the row shows it.
  function exportPerson(p: Person): void {
    const cells: [string, string][] = [
      ['person-name', shownName(p)],
      ['person-grade', gradeOn(p, session.today)],
      ['person-claimed', fig(money(claimedCents(p)))],
      ['person-due-total', fig(shownDue(personDue(p, session.today)))],
      ['person-statement-count', String(p.statementCount)],
      ['person-overdue-total', fig(money(overdueCents(p, session.today)))],
      ['person-hold', p.held ? 'yes' : 'no'],
      ['person-retired', retired(p) ? 'yes' : 'no'],
      ['person-aliases', p.aliases.join(', ')],
      ['person-score', String(personScore(p, session.today))],
    ];
    const lines = ['cell,value', ...cells.map(([k, v]) => [k, v].map(csvValue).join(','))];
    downloadCsv(lines, `person-${sheet}-${p.id}.csv`);
  }

  // A refused action on a person, shown on that person's row until their next action is taken.
  let personErrors = $state<Record<number, string>>({});
  let stating = $state<number | null>(null);
  // The statement date typed on each row (blank: the statement is taken now).
  let asOfDates = $state<Record<number, string>>({});

  async function statement(p: Person): Promise<void> {
    if (stating === p.id) return; // the last statement of this person has not answered yet
    delete personErrors[p.id];
    delete patronErrors[p.id];
    stating = p.id;
    try {
      await takeStatement(sheet, p.id, asOfDates[p.id] ?? '');
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      // the date typed is for this statement only, taken or refused
      delete asOfDates[p.id];
      stating = null;
    }
  }

  async function unstate(p: Person): Promise<void> {
    if (stating === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    stating = p.id;
    try {
      await cancelStatement(sheet, p.id);
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      stating = null;
    }
  }

  // The retirement date typed on each row (blank: the sheet's today).
  // The grade chosen in each row's inline grade select (unset: the grade in force today).
  let inlineGrades = $state<Record<number, string>>({});
  let inlineSaving = $state<number | null>(null);

  // Record the chosen grade from the sheet's today, exactly as the person form would.
  async function saveInlineGrade(p: Person): Promise<void> {
    if (inlineSaving === p.id) return; // the last save of this row has not answered yet
    delete personErrors[p.id];
    delete patronErrors[p.id];
    inlineSaving = p.id;
    try {
      const chosen = inlineGrades[p.id] ?? gradeOn(p, session.today);
      await updatePerson(sheet, p.id, p.version, p.name, chosen, '',
        p.terms === null ? '' : String(p.terms), p.contact ?? '', (p.tags ?? []).join(', '));
      delete inlineGrades[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      inlineSaving = null;
    }
  }

  let retireDates = $state<Record<number, string>>({});
  let retiring = $state<number | null>(null);
  // Retired people are left out of the list unless show retired is on; their claims still count.
  // A restricted user sees only the people of their crews and themselves (see crewmateIds); every
  // other figure on the screen is still over everyone on the sheet.
  let restricted = $derived(settings.roles.some((r) => r.user === session.user && r.role === 'restricted'));
  let seen = $derived(restricted ? crewmateIds(session.user) : null);
  let visible = $derived(people.list.filter((p) => (view.showRetired || !retired(p)) && (seen === null || seen.has(p.id) || quickAdded.ids.includes(p.id))));
  // The list as this screen sorts it; a stable sort, so equal keys keep list order. Only what is
  // shown is reordered: positions, rollups and actions in list order use people.list.
  let shown = $derived.by(() => {
    const key = view.sortBy;
    if (key === 'added') return visible;
    const cmp = (a: string, b: string) => (a < b ? -1 : a > b ? 1 : 0);
    const list = [...visible];
    if (key === 'name') list.sort((a, b) => cmp(nameKey(a.name), nameKey(b.name)));
    else if (key === 'grade') list.sort((a, b) => cmp(gradeOn(a, session.today), gradeOn(b, session.today)));
    else {
      const due = new Map(list.map((p) => [p.id, personDue(p, session.today)]));
      list.sort((a, b) => {
        const x = due.get(a.id) ?? null, y = due.get(b.id) ?? null;
        if (x === null || y === null) return x === y ? 0 : x === null ? 1 : -1;
        return x - y;
      });
    }
    return list;
  });

  async function retire(p: Person): Promise<void> {
    if (retiring === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    retiring = p.id;
    try {
      await retirePerson(sheet, p.id, retireDates[p.id] ?? '');
      delete retireDates[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      retiring = null;
    }
  }

  async function unretire(p: Person): Promise<void> {
    if (retiring === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    retiring = p.id;
    try {
      await unretirePerson(sheet, p.id);
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      retiring = null;
    }
  }

  let moving = $state<number | null>(null);

  async function move(p: Person, direction: 'up' | 'down'): Promise<void> {
    if (moving === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    moving = p.id;
    try {
      await movePerson(sheet, p.id, direction);
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      moving = null;
    }
  }

  // The hold dates typed on each row (from blank: the sheet's today; to blank: open-ended).
  let holdFroms = $state<Record<number, string>>({});
  let holdTos = $state<Record<number, string>>({});
  let holding = $state<number | null>(null);

  async function addHold(p: Person): Promise<void> {
    if (holding === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    holding = p.id;
    try {
      await holdPerson(sheet, p.id, holdFroms[p.id] ?? '', holdTos[p.id] ?? '');
      delete holdFroms[p.id];
      delete holdTos[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      holding = null;
    }
  }

  // The flag reason and until-date typed on each row (until blank: the sheet's today).
  let flagReasons = $state<Record<number, string>>({});
  let flagUntils = $state<Record<number, string>>({});
  let flagging = $state<number | null>(null);

  async function addFlag(p: Person): Promise<void> {
    if (flagging === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    flagging = p.id;
    try {
      await flagPerson(sheet, p.id, flagReasons[p.id] ?? '', flagUntils[p.id] ?? '');
      delete flagReasons[p.id];
      delete flagUntils[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      flagging = null;
    }
  }

  // The approver typed on each row.
  let approverInputs = $state<Record<number, string>>({});
  let approving = $state<number | null>(null);

  async function saveApprover(p: Person): Promise<void> {
    if (approving === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    approving = p.id;
    try {
      await setApprover(sheet, p.id, approverInputs[p.id] ?? '');
      delete approverInputs[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      approving = null;
    }
  }

  // The watch toggle in flight.
  let watching = $state<number | null>(null);

  async function watch(p: Person): Promise<void> {
    if (watching === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    watching = p.id;
    try {
      await toggleWatch(sheet, p.id);
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      watching = null;
    }
  }

  // The alias typed on each row, and the add in flight.
  let aliasInputs = $state<Record<number, string>>({});
  let aliasAdding = $state<number | null>(null);

  async function alias(p: Person): Promise<void> {
    if (aliasAdding === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    aliasAdding = p.id;
    try {
      await addAlias(sheet, p.id, aliasInputs[p.id] ?? '');
      delete aliasInputs[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      aliasAdding = null;
    }
  }

  // The patron chosen on each row, and the add in flight.
  let patronChoices = $state<Record<number, number | null>>({});
  let patronErrors = $state<Record<number, string>>({});
  let patronAdding = $state<number | null>(null);

  // The person's patrons as <name> (<grade today>) <share>, sorted by name, comma and space separated.
  function patronNames(p: Person): string {
    return patronShares(p)
      .map((x) => ({ name: x.patron.name, shown: shownName(x.patron), share: money(x.share) }))
      .sort((a, b) => a.name.localeCompare(b.name))
      .map((x) => `${x.shown} ${x.share}`)
      .join(', ');
  }

  // The person's backing: the sum over their patrons of the patron's settled figures (SETTLED claims
  // dated within the 90 days up to and including the sheet's today) times their share divided by
  // 100, rounded half to even; 0.00 with none.
  function backing(p: Person): string {
    return money(backingCents(p, (x) => recentSettledCents(x, session.today)));
  }

  async function patron(p: Person): Promise<void> {
    if (patronAdding === p.id) return;
    delete patronErrors[p.id];
    delete personErrors[p.id];
    patronAdding = p.id;
    try {
      await addPatron(sheet, p.id, patronChoices[p.id] ?? null);
      delete patronChoices[p.id];
    } catch (e) {
      patronErrors[p.id] = (e as Error).message;
    } finally {
      patronAdding = null;
    }
  }

  // The person chosen on each row to merge into, and the merge in flight.
  let mergeChoices = $state<Record<number, number | null>>({});
  let merging = $state<number | null>(null);

  async function merge(p: Person): Promise<void> {
    if (merging === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    merging = p.id;
    try {
      await mergePerson(sheet, p.id, mergeChoices[p.id] ?? null);
      delete mergeChoices[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      merging = null;
    }
  }

  async function mergeUndo(p: Person): Promise<void> {
    if (merging === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    merging = p.id;
    try {
      await undoMerge(sheet, p.id);
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      merging = null;
    }
  }

  // The sheet id typed on each row to transfer the person to, and the transfer in flight.
  let transferTargets = $state<Record<number, string>>({});
  let transferring = $state<number | null>(null);

  async function transfer(p: Person): Promise<void> {
    if (transferring === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    transferring = p.id;
    try {
      await transferPerson(sheet, p.id, transferTargets[p.id] ?? '');
      delete transferTargets[p.id];
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      transferring = null;
    }
  }

  async function transferUndo(p: Person): Promise<void> {
    if (transferring === p.id) return;
    delete personErrors[p.id];
    delete patronErrors[p.id];
    transferring = p.id;
    try {
      await undoTransfer(sheet, p.id);
    } catch (e) {
      personErrors[p.id] = (e as Error).message;
    } finally {
      transferring = null;
    }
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

  function openEditor(p: Person): void {
    delete personErrors[p.id];
    delete patronErrors[p.id];
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeOn(p, session.today);
    gradeFrom = '';
    terms = p.terms === null ? '' : String(p.terms);
    termsFrom = '';
    contact = p.contact ?? '';
    tags = (p.tags ?? []).join(', ');
    error = '';
  }

  // After a refused save, re-read the store: when someone else saved the person meanwhile, the
  // editor shows (and from now on edits) the current values.
  // Answers whether the editor now shows newer values.
  async function showCurrent(id: number): Promise<boolean> {
    try {
      await loadPeople(sheet);
    } catch {
      return false;
    }
    const current = people.list.find((p) => p.id === id);
    if (current && editingId === id && current.version !== editingVersion) {
      editingVersion = current.version;
      name = current.name;
      grade = gradeOn(current, session.today);
      gradeFrom = '';
      terms = current.terms === null ? '' : String(current.terms);
      termsFrom = '';
      contact = current.contact ?? '';
      tags = (current.tags ?? []).join(', ');
      return true;
    }
    return false;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    const id = editingId;
    try {
      if (id === null) await addPerson(sheet, name, grade, terms, contact, tags, termsFrom);
      else await updatePerson(sheet, id, editingVersion, name, grade, gradeFrom, terms, contact, tags, termsFrom);
      reset();
    } catch (e) {
      const message = (e as Error).message;
      // A save refused for its values (not because someone else saved meanwhile) closes the
      // editor, so the form is ready to add again; the error stays until the form is changed.
      if (id !== null && !(await showCurrent(id))) reset();
      error = message;
    } finally {
      saving = false;
    }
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
    <label>
      Grade from
      <input data-testid="person-form-grade-from" bind:value={gradeFrom} placeholder="YYYY-MM-DD (blank: today)"
        oninput={() => (error = '')} />
    </label>
    <label>
      Terms (days)
      <input data-testid="person-form-terms" bind:value={terms} inputmode="numeric" placeholder="blank: none"
        oninput={() => (error = '')} />
    </label>
    <label>
      Terms from
      <input data-testid="person-form-terms-from" bind:value={termsFrom}
        placeholder="YYYY-MM-DD (blank: from the beginning)" oninput={() => (error = '')} />
    </label>
    <label>
      Contact
      <input data-testid="person-form-contact" bind:value={contact} placeholder="blank: none"
        oninput={() => (error = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" bind:value={tags} placeholder="comma separated"
        oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p role="alert" data-testid="person-form-error">{error}</p>{/if}
  </form>

  <QuickAdd {sheet} />

  <PasteClaims {sheet} />
  <ImportPeople {sheet} />

  <fieldset>
    <legend>Columns</legend>
    {#each COLUMNS as c (c)}
      <label><input type="checkbox" data-testid="column-{c}" checked={columnShown(c)}
        onchange={(e) => setColumnShown(c, e.currentTarget.checked)} /> {c}</label>
    {/each}
  </fieldset>
  <label><input type="checkbox" data-testid="show-retired" bind:checked={view.showRetired} /> Show retired</label>
  <label>
    Sort by
    <select data-testid="sort-by" bind:value={view.sortBy}>
      {#each SORT_KEYS as k (k)}<option value={k}>{k}</option>{/each}
    </select>
  </label>

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <div>
    <label>Snapshot from <input type="date" data-testid="snapshot-from" bind:value={snapshotFrom} /></label>
    <label>to <input type="date" data-testid="snapshot-to" bind:value={snapshotTo} /></label>
    <button type="button" data-testid="snapshot-compare" onclick={compareSnapshots}>Compare</button>
    <ul>
      {#each snapshotLines as line, i (i)}<li data-testid="snapshot-line">{line}</li>{/each}
    </ul>
  </div>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export period figures CSV</button>

  <div>
    <button type="button" data-testid="bulk-open" disabled={bulkOpening} onclick={openSelected}>
      Open selected ({selection.claims.length})
    </button>
    {#if bulkResult}
      <span>opened <span data-testid="bulk-opened">{fig(bulkResult.opened)}</span></span>
      <span>refused <span data-testid="bulk-refused">{fig(bulkResult.refused)}</span></span>
    {/if}
    {#if bulkError}<p role="alert" data-testid="bulk-open-error">{bulkError}</p>{/if}
  </div>

  <div>
    <button type="button" data-testid="bulk-settle" disabled={bulkSettling} onclick={settleSelected}>
      Settle selected ({selection.claims.length})
    </button>
    <span>last batch <span data-testid="bulk-settle-batch">{lastBatch(people.list) ?? ''}</span></span>
    {#if settleResult}
      <span>settled <span data-testid="bulk-settled">{fig(settleResult.settled)}</span></span>
      <span>refused <span data-testid="bulk-settle-refused">{fig(settleResult.refused)}</span></span>
    {/if}
    {#if settleError}<p role="alert" data-testid="bulk-settle-error">{settleError}</p>{/if}
  </div>

  <div>
    {#if voidReasons.list.length > 0}
      <label>
        Void reason
        <select data-testid="bulk-void-reason" bind:value={voidReason} onchange={() => (voidError = '')}>
          <option value="">—</option>
          {#each voidReasons.list as r (r)}<option value={r}>{r}</option>{/each}
        </select>
      </label>
    {/if}
    <button type="button" data-testid="bulk-void" disabled={bulkVoiding} onclick={voidSelected}>
      Void selected ({selection.claims.length})
    </button>
    {#if voidResult}
      <span>voided <span data-testid="bulk-voided">{fig(voidResult.voided)}</span></span>
      <span>refused <span data-testid="bulk-void-refused">{fig(voidResult.refused)}</span></span>
    {/if}
    {#if voidError}<p role="alert" data-testid="bulk-void-error">{voidError}</p>{/if}
  </div>

  <div>
    <label>
      Move selected to
      <select data-testid="bulk-reassign-to" bind:value={reassignTo} onchange={() => (reassignError = '')}>
        <option value={null}>—</option>
        {#each people.list as o (o.id)}<option value={o.id}>{o.name}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="bulk-reassign" disabled={bulkReassigning} onclick={reassignSelected}>
      Move selected ({selection.claims.length})
    </button>
    {#if reassignResult}
      <span>moved <span data-testid="bulk-reassigned">{fig(reassignResult.reassigned)}</span></span>
      <span>refused <span data-testid="bulk-reassign-refused">{fig(reassignResult.refused)}</span></span>
    {/if}
    {#if reassignError}<p role="alert" data-testid="bulk-reassign-error">{reassignError}</p>{/if}
  </div>

  <div>
    <label>
      Re-date selected to
      <input type="text" data-testid="bulk-redate-date" placeholder="YYYY-MM-DD" bind:value={redateDate}
        oninput={() => (redateError = '')} />
    </label>
    <button type="button" data-testid="bulk-redate" disabled={bulkRedating} onclick={redateSelected}>
      Re-date selected ({selection.claims.length})
    </button>
    {#if redateResult}
      <span>re-dated <span data-testid="bulk-redated">{fig(redateResult.redated)}</span></span>
      <span>refused <span data-testid="bulk-redate-refused">{fig(redateResult.refused)}</span></span>
    {/if}
    {#if redateError}<p role="alert" data-testid="bulk-redate-error">{redateError}</p>{/if}
  </div>

  <div>
    <label>
      Grade selected
      <select data-testid="bulk-grade" bind:value={bulkGradeValue} onchange={() => (bulkGradeError = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      from
      <input data-testid="bulk-grade-from" bind:value={bulkGradeFrom} placeholder="YYYY-MM-DD (blank: today)"
        oninput={() => (bulkGradeError = '')} />
    </label>
    <button type="button" data-testid="bulk-grade-apply" disabled={bulkGrading} onclick={gradeSelected}>
      Grade selected ({selection.people.length})
    </button>
    {#if gradedCount !== null}<span>changed <span data-testid="bulk-graded">{fig(gradedCount)}</span></span>{/if}
    {#if bulkGradeError}<p role="alert" data-testid="person-error">{bulkGradeError}</p>{/if}
  </div>

  <div>
    <label>
      Retire selected from
      <input data-testid="bulk-retire-date" bind:value={bulkRetireDate} placeholder="YYYY-MM-DD (blank: today)"
        oninput={() => (bulkRetireError = '')} />
    </label>
    <button type="button" data-testid="bulk-retire" disabled={bulkRetiring} onclick={retireSelected}>
      Retire selected ({selection.people.length})
    </button>
    {#if retiredCount !== null}<span>retired <span data-testid="bulk-retired">{retiredCount}</span></span>{/if}
    {#if bulkRetireError}<p role="alert" data-testid="person-error">{bulkRetireError}</p>{/if}
  </div>

  <div>
    <label>
      Hold selected from
      <input data-testid="bulk-hold-from" bind:value={bulkHoldFrom} placeholder="YYYY-MM-DD (blank: today)"
        oninput={() => (bulkHoldError = '')} />
    </label>
    <label>
      to
      <input data-testid="bulk-hold-to" bind:value={bulkHoldTo} placeholder="YYYY-MM-DD (blank: open)"
        oninput={() => (bulkHoldError = '')} />
    </label>
    <button type="button" data-testid="bulk-hold" disabled={bulkHolding} onclick={holdSelected}>
      Hold selected ({selection.people.length})
    </button>
    {#if heldCount !== null}<span>held <span data-testid="bulk-held">{heldCount}</span></span>{/if}
    {#if bulkHoldError}<p role="alert" data-testid="person-error">{bulkHoldError}</p>{/if}
  </div>

  <PlanGenerate {sheet} />

  <ul data-testid="person-list">
    {#each shown as p (p.id)}
      {@const aged = agedCents(p, session.today)}
      <li data-testid="person-row-{p.id}">
        <input type="checkbox" data-testid="person-select" aria-label="Select {p.name}"
          checked={selection.people.includes(p.id)}
          onchange={(e) => togglePersonSelected(p.id, e.currentTarget.checked)} />
        <span data-testid="person-name">{shownName(p)}</span>
        {#if columnShown('aliases')}<span>aliases <span data-testid="person-aliases">{p.aliases.join(', ')}</span></span>{/if}
        <span>clashing <span data-testid="person-clashing">{p.clashing ? 'yes' : 'no'}</span></span>
        <label>
          Alias
          <input data-testid="person-alias-input" bind:value={aliasInputs[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <button type="button" data-testid="person-alias-add" disabled={aliasAdding === p.id} onclick={() => alias(p)}>Add alias</button>
        <span data-testid="person-grade">{gradeOn(p, session.today)}</span>
        <label>
          Grade
          <select data-testid="person-inline-grade" value={inlineGrades[p.id] ?? gradeOn(p, session.today)}
            onchange={(e) => { inlineGrades[p.id] = e.currentTarget.value; delete personErrors[p.id]; }}>
            {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
          </select>
        </label>
        <button type="button" data-testid="person-inline-grade-save" disabled={inlineSaving === p.id}
          onclick={() => saveInlineGrade(p)}>Save grade</button>
        {#if columnShown('terms')}<span>terms <span data-testid="person-terms">{p.terms ?? ''}</span></span>{/if}
        {#if columnShown('contact')}<span>contact <span data-testid="person-contact">{p.contact ?? ''}</span></span>{/if}
        <span>tags <span data-testid="person-tags">{(p.tags ?? []).join(', ')}</span></span>
        <span>from sheet <span data-testid="person-origin">{p.origin ?? ''}</span></span>
        {#if columnShown('claimed')}<span>claimed <span data-testid="person-claimed">{fig(money(claimedCents(p)))}</span></span>{/if}
        {#if columnShown('due-total')}<span>due <span data-testid="person-due-total">{fig(shownDue(personDue(p, session.today)))}</span></span>{/if}
        <span>snapshots {#each p.snapshotLines ?? [] as line, i (i)}<span data-testid="person-snapshot-line">{line}</span>{#if i < (p.snapshotLines ?? []).length - 1}; {/if}{/each}</span>
        <span>statements {#each p.statementLines ?? [] as line, i (i)}<span data-testid="person-statement-line-line">{line}</span>{#if i < (p.statementLines ?? []).length - 1}; {/if}{/each}</span>
        <span>settled <span data-testid="person-settled-total">{fig(money(settledCents(p)))}</span></span>
        <span>score <span data-testid="person-score">{personScore(p, session.today)}</span></span>
        <span>band <span data-testid="person-band">{scoreBand(personScore(p, session.today), settings.scoreMid, settings.scoreHigh)}</span></span>
        <span>open <span data-testid="person-open-total">{fig(money(openCents(p)))}</span></span>
        {#each ['OPEN', 'SETTLED'] as st (st)}
          <span>{st.toLowerCase()} claims <span data-testid="person-claims-{st}-count">{p.claims.filter((c) => c.status === st).length}</span></span>
        {/each}
        <span>cut <span data-testid="person-cut-total">{fig(personCutTotal(p.id))}</span></span>
        {#each periods.list as pd (pd.id)}
          <span>{pd.name} due <span data-testid="person-period-{pd.name}-due-total">{fig(money(personPeriodDue(pd, p)))}</span></span>
          <span>{pd.name} carried <span data-testid="person-period-{pd.name}-carried">{fig(money(personPeriodCarried(pd, p)))}</span></span>
        {/each}
        <span>aged 0-30 <span data-testid="person-aged-0-30">{fig(money(aged.upTo30))}</span></span>
        <span>31-60 <span data-testid="person-aged-31-60">{fig(money(aged.upTo60))}</span></span>
        <span>61+ <span data-testid="person-aged-61">{fig(money(aged.over60))}</span></span>
        {#if columnShown('excess')}<span>excess <span data-testid="person-excess">{fig(money(personExcess(p, session.today)))}</span></span>{/if}
        {#if columnShown('overdue-count')}<span>overdue <span data-testid="person-overdue-count">{overdueClaims(p, session.today).length}</span></span>{/if}
        {#if columnShown('overdue-total')}<span>overdue due <span data-testid="person-overdue-total">{fig(money(overdueCents(p, session.today)))}</span></span>{/if}
        {#if columnShown('statement-count')}<span>statements <span data-testid="person-statement-count">{p.statementCount}</span></span>{/if}
        {#if columnShown('stated-total')}<span>last stated <span data-testid="person-stated-total">{fig(p.statedTotal ?? '')}</span></span>{/if}
        {#if columnShown('statement-date')}<span>on <span data-testid="person-statement-date">{p.statementDate ?? ''}</span></span>{/if}
        {#if columnShown('retired')}<span>retired <span data-testid="person-retired">{retired(p) ? 'yes' : 'no'}</span></span>{/if}
        <span>from <span data-testid="person-retired-from">{p.retiredFrom ?? ''}</span></span>
        <ul>
          {#each timeline(p) as line, i (i)}
            <li data-testid="person-timeline-line">{line}</li>
          {/each}
        </ul>
        <ul>
          {#each p.retirements as r, i (i)}
            <li data-testid="person-retirement-line">{r.from} to {r.to}</li>
          {/each}
        </ul>
        {#if columnShown('hold')}<span>on hold <span data-testid="person-hold">{p.held ? 'yes' : 'no'}</span></span>{/if}
        <span>active <span data-testid="person-active">{active(p, session.today) ? 'yes' : 'no'}</span></span>
        <ul>
          {#each p.holds as h, i (i)}
            <li data-testid="person-hold-line">held from {h.from} to {h.to ?? 'open'}</li>
          {/each}
        </ul>
        <label>
          Hold from
          <input data-testid="person-hold-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={holdFroms[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <label>
          to
          <input data-testid="person-hold-to" placeholder="YYYY-MM-DD (blank: open)" bind:value={holdTos[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <button type="button" data-testid="person-hold-toggle" disabled={holding === p.id} onclick={() => addHold(p)}>Hold</button>
        <span>Flagged <strong data-testid="person-flag-shown">{p.flag ?? ''}</strong></span>
        <label>
          Flag reason
          <input data-testid="person-flag-reason" bind:value={flagReasons[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <label>
          until
          <input data-testid="person-flag-until" placeholder="YYYY-MM-DD (blank: today)" bind:value={flagUntils[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <button type="button" data-testid="person-flag" disabled={flagging === p.id} onclick={() => addFlag(p)}>Flag</button>
        <span>Approver <strong data-testid="person-approver">{p.approver ?? ''}</strong></span>
        <label>
          Approver
          <input data-testid="person-approver-input" placeholder="user name" bind:value={approverInputs[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <button type="button" data-testid="person-approver-save" disabled={approving === p.id} onclick={() => saveApprover(p)}>Set approver</button>
        <span>Watched <strong data-testid="person-watched">{watchedBy(p, session.user) ? 'yes' : 'no'}</strong></span>
        <button type="button" data-testid="person-watch" disabled={watching === p.id} onclick={() => watch(p)}>
          {watchedBy(p, session.user) ? 'Unwatch' : 'Watch'}</button>
        <button type="button" data-testid="person-edit-{p.id}" onclick={() => openEditor(p)}>Edit</button>
        <label>
          Statement as of
          <input data-testid="person-statement-asof" placeholder="YYYY-MM-DD (blank: now)" bind:value={asOfDates[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <button type="button" data-testid="person-statement" disabled={stating === p.id} onclick={() => statement(p)}>Statement</button>
        <button type="button" data-testid="person-unstate" disabled={stating === p.id} onclick={() => unstate(p)}>Cancel statement</button>
        <button type="button" data-testid="person-export-statement" onclick={() => exportStatement(p)}>Export statement CSV</button>
        <button type="button" data-testid="person-export" onclick={() => exportPerson(p)}>Export row CSV</button>
        <label>
          Retire from
          <input data-testid="person-retire-date" placeholder="YYYY-MM-DD" bind:value={retireDates[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <button type="button" data-testid="person-move-up" disabled={moving === p.id} onclick={() => move(p, 'up')}>Move up</button>
        <button type="button" data-testid="person-move-down" disabled={moving === p.id} onclick={() => move(p, 'down')}>Move down</button>
        <button type="button" data-testid="person-retire" disabled={retiring === p.id} onclick={() => retire(p)}>Retire</button>
        <button type="button" data-testid="person-unretire" disabled={retiring === p.id} onclick={() => unretire(p)}>Unretire</button>
        {#if columnShown('patrons')}<span>patrons <span data-testid="person-patrons">{patronNames(p)}</span></span>{/if}
        {#if columnShown('backing')}<span>backing <span data-testid="person-backing">{fig(backing(p))}</span></span>{/if}
        <label>
          Patron
          <select data-testid="person-patron-select" bind:value={patronChoices[p.id]}
            onchange={() => delete patronErrors[p.id]}>
            <option value={null}></option>
            {#each people.list.filter((x) => x.id !== p.id) as x (x.id)}<option value={x.id}>{x.name}</option>{/each}
          </select>
        </label>
        <button type="button" data-testid="person-patron-add" disabled={patronAdding === p.id} onclick={() => patron(p)}>Add patron</button>
        <label>
          Merge into
          <select data-testid="person-merge-into" bind:value={mergeChoices[p.id]}
            onchange={() => delete personErrors[p.id]}>
            <option value={null}></option>
            {#each people.list as x (x.id)}<option value={x.id}>{x.name}</option>{/each}
          </select>
        </label>
        <button type="button" data-testid="person-merge" disabled={merging === p.id} onclick={() => merge(p)}>Merge</button>
        <button type="button" data-testid="person-merge-undo" disabled={merging === p.id}
          onclick={() => mergeUndo(p)}>Undo last merge</button>
        <label>
          Transfer to sheet
          <input data-testid="person-transfer-to" bind:value={transferTargets[p.id]}
            oninput={() => delete personErrors[p.id]} />
        </label>
        <button type="button" data-testid="person-transfer" disabled={transferring === p.id} onclick={() => transfer(p)}>Transfer</button>
        {#if p.origin}
          <button type="button" data-testid="person-transfer-undo" disabled={transferring === p.id}
            onclick={() => transferUndo(p)}>Undo transfer</button>
        {/if}
        {#if patronErrors[p.id]}<p role="alert" data-testid="person-patron-error">{patronErrors[p.id]}</p>{/if}
        {#if personErrors[p.id]}<p role="alert" data-testid="person-error">{personErrors[p.id]}</p>{/if}
        <Plans {sheet} person={p} />
        <Claims {sheet} person={p} />
      </li>
    {/each}
  </ul>
  <p>Claimed total <strong data-testid="rollup-claimed-total">{fig(claimedTotal)}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{fig(dueTotal)}</strong></p>
  <p>Settled total <strong data-testid="rollup-settled-total">{fig(settledTotal)}</strong></p>
  <p>Open total <strong data-testid="rollup-open-total">{fig(openTotal)}</strong></p>
  <p>Cut total <strong data-testid="rollup-cut-total">{fig(cutTotal)}</strong></p>
  <p>Aged 0-30 <strong data-testid="rollup-aged-0-30">{fig(money(agedTotal.upTo30))}</strong>,
    31-60 <strong data-testid="rollup-aged-31-60">{fig(money(agedTotal.upTo60))}</strong>,
    61+ <strong data-testid="rollup-aged-61">{fig(money(agedTotal.over60))}</strong></p>
  <p>Overdue <strong data-testid="rollup-overdue-count">{overdueCount}</strong>
    totalling <strong data-testid="rollup-overdue-total">{fig(overdueTotal)}</strong></p>
</section>
