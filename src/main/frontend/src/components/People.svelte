<script lang="ts">
  import { COLUMNS, shows, setColumnShown } from '../columns.svelte';
  import { fig } from '../locale.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { HttpError, isPersonRetired } from '../api/http';
  import { session } from '../session.svelte';
  import {
    people, view, SORT_KEYS, loadPeople, liveClaims, claimedClaims, addPerson, quickAdd, pasteClaims, importPeople, updatePerson, StalePersonError, selectedPeople, bulkGrade, bulkRetire, bulkHold, gradeOf, gradeNow, type Grade, type Person,
  } from '../people.svelte';
  import { claims, loadClaims, claimsOf, sumAmounts, AMOUNT, selectedClaims, bulkOpen, bulkSettle, bulkReassign, bulkRedate, bulkVoid } from '../claims.svelte';
  import { voidReasons } from '../voidReasons.svelte';
  import { loadRates, personDueCents, claimDueCents, showDue, showHundredths } from '../rates.svelte';
  import PersonRow from './PersonRow.svelte';
  import Rates from './Rates.svelte';
  import Periods from './Periods.svelte';
  import { loadPeriods, periodOf, periods, personPeriodDueCents, personPeriodCarriedCents } from '../periods.svelte';
  import Settings from './Settings.svelte';
  import Holidays from './Holidays.svelte';
  import Grades from './Grades.svelte';
  import VoidReasons from './VoidReasons.svelte';
  import Notes from './Notes.svelte';
  import Templates from './Templates.svelte';
  import Pools from './Pools.svelte';
  import Crews from './Crews.svelte';
  import { sheetCutTotal } from '../pools.svelte';
  import { loadPlans, generatePlans } from '../plans.svelte';
  import AuditViewer from './AuditViewer.svelte';
  import Activity from './Activity.svelte';
  import Summary from './Summary.svelte';
  import Duplicates from './Duplicates.svelte';
  import { sheetDueTotal, sheetOverdue, sheetSettledOpen, sheetAged, tagDueTotals, monthDueTotals, nameKey, visiblePeople } from '../totals.svelte';
  import { loadSettings } from '../settings.svelte';
  import { loadHolidays } from '../holidays.svelte';
  import { grades, isGradeRetired } from '../grades.svelte';

  // Retired people have no row unless "show retired" is on; once their retirement date is reached
  // only their settled claims and those bound by a statement count in the totals.
  // A restricted user has rows only for the people of their crews and themselves.
  const visible = $derived(visiblePeople(session.user));
  const shown = $derived(people.list.filter((p) => (view.showRetired || p.retiredFrom === null) && (visible === null || visible.has(p.id))));

  // The rows as this screen sorts them; only the screen's order changes, never the list order.
  // Array.prototype.sort is stable, so equal keys keep list order.
  const sorted = $derived.by(() => {
    const key = view.sortBy;
    if (key === 'added') return shown;
    if (key === 'name') {
      return [...shown].sort((a, b) => {
        const x = nameKey(a.name), y = nameKey(b.name);
        return x < y ? -1 : x > y ? 1 : 0;
      });
    }
    if (key === 'grade') {
      // A person with no grade in force goes last.
      const g = (p: Person) => gradeOf(p) ?? '~';
      return [...shown].sort((a, b) => (g(a) < g(b) ? -1 : g(a) > g(b) ? 1 : 0));
    }
    const due = new Map(shown.map((p) => [p.id, personDueCents(liveClaims(p, claimsOf(p.id)), p)]));
    return [...shown].sort((a, b) => {
      const x = due.get(a.id) ?? null, y = due.get(b.id) ?? null;
      if (x === null || y === null) return x === y ? 0 : x === null ? 1 : -1;
      return x < y ? -1 : x > y ? 1 : 0;
    });
  });

  // A hold leaves a claim in the claimed total (it leaves only the due figures).
  const claimedTotal = $derived(sumAmounts(people.list.flatMap((p) => claimedClaims(p, claimsOf(p.id))).filter((c) => c.corrects === null)));

  // The sheet's totals, the same figures the header repeats.
  const dueTotal = $derived(sheetDueTotal());
  const overdue = $derived(sheetOverdue());
  const settledOpen = $derived(sheetSettledOpen());
  const aged = $derived(sheetAged());
  const tagTotals = $derived(tagDueTotals());
  const monthTotals = $derived(monthDueTotals());

  // A CSV value: wrapped in double quotes (with any quote inside doubled) when it holds a comma,
  // a quote or a line break.
  // Downloads every person, retired ones included, in list order, with the figures their rows show.
  // Both exports re-read the sheet first (as of the screen's as-of date when it has one, or with its
  // preview date while one is set — the file then carries the preview figures, worked out on
  // figureDay()), so a file never carries figures from before the screen last changed what it shows.
  let exportError = $state('');
  async function rereadForExport(): Promise<boolean> {
    exportError = '';
    const sheet = session.sheet;
    try {
      await Promise.all([loadClaims(sheet), loadPeople(sheet), loadRates(sheet), loadPeriods(sheet), loadSettings(sheet), loadHolidays(sheet)]);
      return true;
    } catch {
      exportError = 'Could not read the people on this sheet.';
      return false;
    }
  }

  async function exportPeople(): Promise<void> {
    if (!(await rereadForExport())) return;
    const lines = ['name,grade,retired-from,due-total'];
    for (const p of people.list) {
      const due = showDue(personDueCents(liveClaims(p, claimsOf(p.id)), p));
      lines.push([p.name, gradeOf(p) ?? '', p.retiredFrom ?? '', due].map(csvValue).join(','));
    }
    downloadCsv(lines, `people-${session.sheet}.csv`);
  }

  // Downloads every claim: people in list order (retired ones included), each person's claims
  // oldest first, with the figures their rows show.
  async function exportClaims(): Promise<void> {
    if (!(await rereadForExport())) return;
    const lines = ['person,number,date,amount,due,status,period'];
    for (const p of people.list) {
      for (const c of [...claimsOf(p.id)].reverse()) {
        const due = showDue(claimDueCents(c, p));
        lines.push([p.name, c.number ?? '', c.date, c.amount, due, c.status, periodOf(c.dueBy)?.name ?? ''].map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `claims-${session.sheet}.csv`);
  }

  // Downloads each person's figure and carried figure for every period: people in list order,
  // periods in the order they were added, with the figures their rows show.
  async function exportPeriods(): Promise<void> {
    if (!(await rereadForExport())) return;
    const lines = ['person,period,figure,carried'];
    const added = [...periods.list].sort((a, b) => a.id - b.id);
    for (const p of people.list) {
      for (const period of added) {
        const figure = showHundredths(personPeriodDueCents(period, p));
        const carried = showHundredths(personPeriodCarriedCents(period, p));
        lines.push([p.name, period.name, figure, carried].map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `periods-${session.sheet}.csv`);
  }

  let editingId = $state<number | null>(null);
  // The version of the person the editor loaded; a save is refused if the store has moved on.
  let editingVersion = 0;
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;
  let name = $state('');
  let grade = $state<Grade>('A');
  // The date the edited grade applies from; blank is the sheet's today.
  let gradeFrom = $state('');
  // The person's own terms in days; blank is none.
  let terms = $state('');
  // The date the edited terms apply from; blank is the beginning of time.
  let termsFrom = $state('');
  // The person's contact; blank is none.
  let contact = $state('');
  // The person's tags, comma separated; blank is none.
  let tags = $state('');
  let formError = $state('');

  // Every load of a sheet (including re-loading the same one) re-reads its people.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    reset();
    quickName = '';
    quickAmount = '';
    quickError = '';
    pasteText = '';
    pasteAdded = null;
    pasteError = '';
    planMade = null;
    planError = '';
    loadPlans(sheet).catch(() => (planError = 'Could not read the plans on this sheet.'));
    importText = '';
    importResult = null;
    importError = '';
    bulkResult = null;
    bulkError = '';
    settleResult = null;
    settleError = '';
    reassignTo = '';
    reassignResult = null;
    reassignError = '';
    redateDate = '';
    redateResult = null;
    redateError = '';
    bulkGradeValue = 'A';
    bulkGradeFrom = '';
    bulkGraded = null;
    bulkGradeError = '';
    bulkRetireDate = '';
    bulkRetired = null;
    bulkRetireError = '';
    bulkHoldFrom = '';
    bulkHoldTo = '';
    bulkHeld = null;
    bulkHoldError = '';
    // The sheet shows as loaded once its people and claims are on screen (until then, the one before).
    const load = session.loadCount;
    Promise.all([loadClaims(sheet), loadPeople(sheet), loadRates(sheet), loadPeriods(sheet), loadSettings(sheet)])
      .catch(() => (formError = 'Could not read the people on this sheet.'))
      .finally(() => {
        if (session.sheet === sheet && session.loadCount === load) session.shown = sheet;
      });
  });

  // The last bulk open's counts; gone while one runs.
  let bulkResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkError = $state('');
  let bulkRunning = false;

  async function openSelected(): Promise<void> {
    if (bulkRunning) return;
    bulkResult = null;
    bulkError = '';
    bulkRunning = true;
    try {
      bulkResult = await bulkOpen([...selectedClaims]);
    } catch {
      bulkError = 'Could not open the selected claims.';
    } finally {
      bulkRunning = false;
    }
  }

  // The last bulk move's counts; gone while one runs.
  let reassignTo = $state('');
  let reassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let reassignError = $state('');
  let reassignRunning = false;

  async function reassignSelected(): Promise<void> {
    if (reassignRunning) return;
    reassignResult = null;
    reassignError = '';
    if (!reassignTo) {
      reassignError = 'Choose the person to move the claims to.';
      return;
    }
    reassignRunning = true;
    try {
      reassignResult = await bulkReassign([...selectedClaims], Number(reassignTo));
    } catch {
      reassignError = 'Could not move the selected claims.';
    } finally {
      reassignRunning = false;
    }
  }

  // The last bulk re-date's counts; gone while one runs.
  let redateDate = $state('');
  let redateResult = $state<{ redated: number; refused: number } | null>(null);
  let redateError = $state('');
  let redateRunning = false;

  async function redateSelected(): Promise<void> {
    if (redateRunning) return;
    redateResult = null;
    redateError = '';
    const date = redateDate.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      redateError = 'Type the new date as yyyy-mm-dd.';
      return;
    }
    redateRunning = true;
    try {
      redateResult = await bulkRedate([...selectedClaims], date);
    } catch {
      redateError = 'Could not re-date the selected claims.';
    } finally {
      redateRunning = false;
    }
  }

  // The last bulk void's counts; gone while one runs.
  let voidReason = $state('');
  let voidResult = $state<{ voided: number; refused: number } | null>(null);
  let voidError = $state('');
  let voidRunning = false;

  async function voidSelected(): Promise<void> {
    if (voidRunning) return;
    voidResult = null;
    voidError = '';
    voidRunning = true;
    try {
      const reason = voidReasons.list.some((r) => r.reason === voidReason) ? voidReason : '';
      voidResult = await bulkVoid([...selectedClaims], reason);
    } catch {
      voidError = 'Could not void the selected claims.';
    } finally {
      voidRunning = false;
    }
  }

  // The last bulk settle's counts; gone while one runs.
  let settleResult = $state<{ settled: number; refused: number } | null>(null);
  let settleError = $state('');
  let settleRunning = false;

  async function settleSelected(): Promise<void> {
    if (settleRunning) return;
    settleResult = null;
    settleError = '';
    settleRunning = true;
    try {
      settleResult = await bulkSettle([...selectedClaims]);
    } catch {
      settleError = 'Could not settle the selected claims.';
    } finally {
      settleRunning = false;
    }
  }

  // The bulk grade: the selected people get the grade from the from-date (blank: the sheet's
  // today); the last count is gone while one runs.
  let bulkGradeValue = $state<Grade>('A');
  let bulkGradeFrom = $state('');
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGrading = false;

  async function gradeSelected(): Promise<void> {
    if (bulkGrading) return;
    bulkGraded = null;
    bulkGradeError = '';
    const from = bulkGradeFrom.trim();
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      bulkGradeError = 'Type the from-date as yyyy-mm-dd.';
      return;
    }
    // Only people with a row can be selected: a ticked person since hidden is left out.
    const ids = shown.filter((p) => selectedPeople.has(p.id)).map((p) => p.id);
    if (ids.length === 0) {
      bulkGradeError = 'Select at least one person.';
      return;
    }
    bulkGrading = true;
    try {
      bulkGraded = await bulkGrade(ids, bulkGradeValue, from);
    } catch {
      bulkGradeError = 'Could not change the grade of the selected people.';
    } finally {
      bulkGrading = false;
    }
  }

  // The bulk retire: the selected people are retired from the date (blank: the sheet's today); the
  // last count is gone while one runs.
  let bulkRetireDate = $state('');
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');
  let bulkRetiring = false;

  async function retireSelected(): Promise<void> {
    if (bulkRetiring) return;
    bulkRetired = null;
    bulkRetireError = '';
    const date = bulkRetireDate.trim();
    if (date && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      bulkRetireError = 'Type the date as yyyy-mm-dd.';
      return;
    }
    const ids = shown.filter((p) => selectedPeople.has(p.id)).map((p) => p.id);
    if (ids.length === 0) {
      bulkRetireError = 'Select at least one person.';
      return;
    }
    bulkRetiring = true;
    try {
      bulkRetired = await bulkRetire(ids, date);
    } catch {
      bulkRetireError = 'Could not retire the selected people.';
    } finally {
      bulkRetiring = false;
    }
  }

  // The bulk hold: the selected people are held from the from-date (blank: the sheet's today) to the
  // optional to-date; the last count is gone while one runs.
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');
  let bulkHolding = false;

  async function holdSelected(): Promise<void> {
    if (bulkHolding) return;
    bulkHeld = null;
    bulkHoldError = '';
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    if ((from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      bulkHoldError = 'Type the dates as yyyy-mm-dd.';
      return;
    }
    const ids = shown.filter((p) => selectedPeople.has(p.id)).map((p) => p.id);
    if (ids.length === 0) {
      bulkHoldError = 'Select at least one person.';
      return;
    }
    bulkHolding = true;
    try {
      bulkHeld = await bulkHold(ids, from, to);
    } catch {
      bulkHoldError = 'Could not hold the selected people.';
    } finally {
      bulkHolding = false;
    }
  }

  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickSubmitting = false;

  async function submitQuick(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickSubmitting) return;
    quickError = '';
    if (!quickName.trim()) {
      quickError = 'A name is required.';
      return;
    }
    const amount = quickAmount.trim();
    if (!amount) {
      quickError = 'An amount is required.';
      return;
    }
    if (!AMOUNT.test(amount)) {
      quickError = 'The amount must be 0.00 or more, with up to two decimals.';
      return;
    }
    quickSubmitting = true;
    try {
      await quickAdd(quickName, amount);
      quickName = '';
      quickAmount = '';
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      quickError = isPersonRetired(e)
        ? 'Could not add the claim: the person is retired before that date.'
        : message ? `${message}.` : 'Could not add the claim.';
    } finally {
      quickSubmitting = false;
    }
  }

  // The plans' generate button: the last count is gone while one runs.
  let planMade = $state<number | null>(null);
  let planError = $state('');
  let generating = false;

  async function runGenerate(): Promise<void> {
    if (generating) return;
    planMade = null;
    planError = '';
    generating = true;
    try {
      planMade = await generatePlans();
    } catch {
      planError = 'Could not generate the plans\' claims.';
    } finally {
      generating = false;
    }
  }

  // The paste box: lines of name,amount,date,note; the last paste's count is gone while one runs.
  let pasteText = $state('');
  let pasteAdded = $state<number | null>(null);
  let pasteError = $state('');
  let pasting = false;

  async function submitPaste(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (pasting) return;
    pasteAdded = null;
    pasteError = '';
    if (!pasteText.trim()) {
      pasteError = 'Paste at least one line of name,amount,date,note.';
      return;
    }
    pasting = true;
    try {
      pasteAdded = await pasteClaims(pasteText);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      pasteError = message ? `Nothing was added: ${message}.` : 'Nothing was added.';
    } finally {
      pasting = false;
    }
  }

  // The import box: lines of name,grade,terms,contact; the last import's count is gone while one runs.
  let importText = $state('');
  let importResult = $state<{ added: number; updated: number } | null>(null);
  let importError = $state('');
  let importing = false;

  async function submitImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importResult = null;
    importError = '';
    if (!importText.trim()) {
      importError = 'Paste at least one line of name,grade,terms,contact.';
      return;
    }
    importing = true;
    try {
      importResult = await importPeople(importText);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      importError = message ? `Nobody was imported: ${message}.` : 'Nobody was imported.';
    } finally {
      importing = false;
    }
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    gradeFrom = '';
    termsFrom = '';
    terms = '';
    contact = '';
    tags = '';
    formError = '';
  }

  function openEditor(p: Person): void {
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeNow(p) ?? 'A';
    gradeFrom = '';
    termsFrom = '';
    terms = p.terms === null || p.terms === undefined ? '' : String(p.terms);
    contact = p.contact ?? '';
    tags = (p.tags ?? []).join(', ');
    formError = '';
  }

  // A refused save of the editor closes it (nothing was written; the person is opened again to
  // edit), so the form is back to adding; a refused add keeps what was typed. Either shows why.
  function refuse(message: string): void {
    if (editingId !== null) reset();
    formError = message;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    if (!name.trim()) {
      refuse('A name is required.');
      return;
    }
    const from = gradeFrom.trim();
    if (editingId !== null && from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      refuse('Type the from-date as yyyy-mm-dd.');
      return;
    }
    const daysFrom = termsFrom.trim();
    if (editingId !== null && daysFrom && !/^\d{4}-\d{2}-\d{2}$/.test(daysFrom)) {
      refuse('Type the terms from-date as yyyy-mm-dd.');
      return;
    }
    const days = terms.trim();
    if (days && !/^\d+$/.test(days)) {
      refuse('The terms must be a whole number of days, 0 or more.');
      return;
    }
    submitting = true;
    try {
      if (editingId === null) {
        await addPerson(name, grade, days, contact.trim(), tags);
      } else {
        await updatePerson(editingId, name, grade, from, days, contact.trim(), editingVersion, tags, daysFrom);
      }
      reset();
    } catch (e) {
      if (e instanceof StalePersonError) {
        // Show what is stored now; the editor stays on the version it loaded, so saving again
        // needs the editor opened again.
        name = e.current.name;
        grade = gradeNow(e.current) ?? 'A';
        terms = e.current.terms === null ? '' : String(e.current.terms);
        contact = e.current.contact ?? '';
        tags = (e.current.tags ?? []).join(', ');
        formError = 'Someone else has saved this person since you opened it. Open it again to edit.';
        return;
      }
      if (e instanceof HttpError && e.status === 409) {
        const title = (e.body as { title?: string } | null)?.title ?? '';
        refuse(/contact/i.test(title) ? 'That contact is already in use on this sheet.'
          : 'That name is already in use on this sheet.');
        return;
      }
      refuse(editingId === null ? 'Could not add the person.' : 'Could not save the person.');
    } finally {
      submitting = false;
    }
  }
</script>

<Rates />
<Grades />

<Periods />

<Settings />

<Holidays />

<VoidReasons />
<Notes />

<Templates />

<Pools />
<Crews />
<AuditViewer />
<Activity />

<Summary />
<Duplicates />

<section data-testid="people">
  <h2>People</h2>
  <fieldset class="columns">
    <legend>Columns shown</legend>
    {#each COLUMNS as col (col)}
      <label><input type="checkbox" data-testid="column-{col}" checked={shows(col)}
        onchange={(e) => setColumnShown(col, e.currentTarget.checked).catch(() => {})} /> {col}</label>
    {/each}
  </fieldset>
  <form data-testid="person-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Name <input data-testid="person-form-name" bind:value={name} /></label>
    <label>Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each grades.list as g (g)}<option value={g}>{g}{isGradeRetired(g) ? ' (retired)' : ''}</option>{/each}
      </select>
    </label>
    <label>Terms
      <input data-testid="person-form-terms" inputmode="numeric" placeholder="none" bind:value={terms} />
    </label>
    <label>Contact
      <input data-testid="person-form-contact" placeholder="none" bind:value={contact} />
    </label>
    <label>Tags
      <input data-testid="person-form-tags" placeholder="none" bind:value={tags} />
    </label>
    {#if editingId !== null}
      <label>Grade from
        <input data-testid="person-form-grade-from" placeholder="today" bind:value={gradeFrom} />
      </label>
      <label>Terms from
        <input data-testid="person-form-terms-from" placeholder="the beginning" bind:value={termsFrom} />
      </label>
    {/if}
    <button type="submit" data-testid="person-form-submit">{editingId === null ? 'Add person' : 'Save'}</button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error" role="alert">{formError}</p>{/if}
  </form>

  <form data-testid="quick-add" onsubmit={submitQuick} oninput={() => (quickError = '')}>
    <label>Name <input data-testid="quick-name" bind:value={quickName} /></label>
    <label>Amount <input data-testid="quick-amount" inputmode="decimal" bind:value={quickAmount} /></label>
    <button type="submit" data-testid="quick-submit">Quick add</button>
    {#if quickError}<p data-testid="quick-error" role="alert">{quickError}</p>{/if}
  </form>

  <p>
    <button type="button" data-testid="plan-generate" onclick={runGenerate}>Generate plan claims</button>
    {#if planMade !== null}Made <strong data-testid="plan-generated-count">{planMade}</strong>{/if}
    {#if planError}<span data-testid="plan-generate-error" role="alert">{planError}</span>{/if}
  </p>

  <form data-testid="paste-box" onsubmit={submitPaste} oninput={() => (pasteError = '')}>
    <label>Paste claims (name,amount,date,note per line)
      <textarea data-testid="paste-claims" rows="4" bind:value={pasteText}></textarea>
    </label>
    <button type="submit" data-testid="paste-submit">Add claims</button>
    {#if pasteAdded !== null}Added <strong data-testid="paste-added">{pasteAdded}</strong>{/if}
    {#if pasteError}<p data-testid="paste-error" role="alert">{pasteError}</p>{/if}
  </form>

  <form data-testid="import-box" onsubmit={submitImport} oninput={() => (importError = '')}>
    <label>Import people (name,grade,terms,contact per line)
      <textarea data-testid="import-people" rows="4" bind:value={importText}></textarea>
    </label>
    <button type="submit" data-testid="import-submit">Import people</button>
    {#if importResult !== null}Added <strong data-testid="import-added">{importResult.added}</strong>,
      updated <strong data-testid="import-updated">{importResult.updated}</strong>{/if}
    {#if importError}<p data-testid="import-error" role="alert">{importError}</p>{/if}
  </form>

  <p>Claimed total: <strong data-testid="rollup-claimed-total">{fig(claimedTotal)}</strong></p>
  <p>Due total: <strong data-testid="rollup-due-total">{fig(dueTotal)}</strong></p>
  <p>Settled total: <strong data-testid="rollup-settled-total">{fig(settledOpen.settled)}</strong></p>
  <p>Open total: <strong data-testid="rollup-open-total">{fig(settledOpen.open)}</strong></p>
  <p>Cut total: <strong data-testid="rollup-cut-total">{fig(sheetCutTotal())}</strong></p>
  <p>Aged 0–30 <strong data-testid="rollup-aged-0-30">{fig(aged.upTo30)}</strong>,
    31–60 <strong data-testid="rollup-aged-31-60">{fig(aged.upTo60)}</strong>,
    61+ <strong data-testid="rollup-aged-61">{fig(aged.over60)}</strong></p>
  <p>Overdue: <strong data-testid="rollup-overdue-count">{overdue.count}</strong>
    totalling <strong data-testid="rollup-overdue-total">{fig(overdue.total)}</strong></p>
  {#if tagTotals.length > 0}
    <p>Due by tag:
      {#each tagTotals as t (t.tag)}
        <span>{t.tag} <strong data-testid="tag-{t.tag}-due-total">{fig(t.total)}</strong></span>
      {/each}
    </p>
  {/if}
  {#if monthTotals.length > 0}
    <p>Due by month:
      {#each monthTotals as m (m.month)}
        <span>{m.month} <strong data-testid="month-{m.month}-due-total">{fig(m.total)}</strong></span>
      {/each}
    </p>
  {/if}

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export CSV</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims CSV</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods CSV</button>
  {#if exportError}<p data-testid="export-error" role="alert">{exportError}</p>{/if}

  <p>
    <button type="button" data-testid="bulk-open" onclick={openSelected}>Open selected ({selectedClaims.size})</button>
    {#if bulkResult}
      Opened <strong data-testid="bulk-opened">{bulkResult.opened}</strong>,
      refused <strong data-testid="bulk-refused">{bulkResult.refused}</strong>
    {/if}
    {#if bulkError}<span data-testid="bulk-open-error" role="alert">{bulkError}</span>{/if}
  </p>

  <p>
    <button type="button" data-testid="bulk-settle" onclick={settleSelected}>Settle selected ({selectedClaims.size})</button>
    Last batch <strong data-testid="bulk-settle-batch">{claims.lastBatch || ''}</strong>
    {#if settleResult}
      Settled <strong data-testid="bulk-settled">{settleResult.settled}</strong>,
      refused <strong data-testid="bulk-settle-refused">{settleResult.refused}</strong>
    {/if}
    {#if settleError}<span data-testid="bulk-settle-error" role="alert">{settleError}</span>{/if}
  </p>

  <p>
    <select data-testid="bulk-reassign-to" aria-label="Move selected to" bind:value={reassignTo}
      onchange={() => (reassignError = '')}>
      <option value="">Move to…</option>
      {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="bulk-reassign" onclick={reassignSelected}>Move selected ({selectedClaims.size})</button>
    {#if reassignResult}
      Moved <strong data-testid="bulk-reassigned">{reassignResult.reassigned}</strong>,
      refused <strong data-testid="bulk-reassign-refused">{reassignResult.refused}</strong>
    {/if}
    {#if reassignError}<span data-testid="bulk-reassign-error" role="alert">{reassignError}</span>{/if}
  </p>

  <p>
    <label>Re-date to <input data-testid="bulk-redate-date" placeholder="yyyy-mm-dd" bind:value={redateDate}
      oninput={() => (redateError = '')} /></label>
    <button type="button" data-testid="bulk-redate" onclick={redateSelected}>Re-date selected ({selectedClaims.size})</button>
    {#if redateResult}
      Re-dated <strong data-testid="bulk-redated">{redateResult.redated}</strong>,
      refused <strong data-testid="bulk-redate-refused">{redateResult.refused}</strong>
    {/if}
    {#if redateError}<span data-testid="bulk-redate-error" role="alert">{redateError}</span>{/if}
  </p>

  <p>
    {#if voidReasons.list.length > 0}
      <select data-testid="bulk-void-reason" aria-label="Reason to void selected" bind:value={voidReason}
        onchange={() => (voidError = '')}>
        <option value="">Void reason…</option>
        {#each voidReasons.list as r (r.reason)}<option value={r.reason}>{r.reason}</option>{/each}
      </select>
    {/if}
    <button type="button" data-testid="bulk-void" onclick={voidSelected}>Void selected ({selectedClaims.size})</button>
    {#if voidResult}
      Voided <strong data-testid="bulk-voided">{voidResult.voided}</strong>,
      refused <strong data-testid="bulk-void-refused">{voidResult.refused}</strong>
    {/if}
    {#if voidError}<span data-testid="bulk-void-error" role="alert">{voidError}</span>{/if}
  </p>

  <p oninput={() => (bulkGradeError = '')}>
    <label>Grade
      <select data-testid="bulk-grade" bind:value={bulkGradeValue} onchange={() => (bulkGradeError = '')}>
        {#each grades.list as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>from <input data-testid="bulk-grade-from" placeholder="today" bind:value={bulkGradeFrom} /></label>
    <button type="button" data-testid="bulk-grade-apply" onclick={gradeSelected}>Grade selected ({selectedPeople.size})</button>
    {#if bulkGraded !== null}Changed <strong data-testid="bulk-graded">{bulkGraded}</strong>{/if}
    {#if bulkGradeError}<span data-testid="person-error" role="alert">{bulkGradeError}</span>{/if}
  </p>

  <p oninput={() => (bulkRetireError = '')}>
    <label>Retire from <input data-testid="bulk-retire-date" placeholder="today" bind:value={bulkRetireDate} /></label>
    <button type="button" data-testid="bulk-retire" onclick={retireSelected}>Retire selected ({selectedPeople.size})</button>
    {#if bulkRetired !== null}Retired <strong data-testid="bulk-retired">{bulkRetired}</strong>{/if}
    {#if bulkRetireError}<span data-testid="person-error" role="alert">{bulkRetireError}</span>{/if}
  </p>

  <p oninput={() => (bulkHoldError = '')}>
    <label>Hold from <input data-testid="bulk-hold-from" placeholder="today" bind:value={bulkHoldFrom} /></label>
    <label>to <input data-testid="bulk-hold-to" placeholder="no end" bind:value={bulkHoldTo} /></label>
    <button type="button" data-testid="bulk-hold" onclick={holdSelected}>Hold selected ({selectedPeople.size})</button>
    {#if bulkHeld !== null}Held <strong data-testid="bulk-held">{bulkHeld}</strong>{/if}
    {#if bulkHoldError}<span data-testid="person-error" role="alert">{bulkHoldError}</span>{/if}
  </p>

  <label><input type="checkbox" data-testid="show-retired" bind:checked={view.showRetired} /> Show retired</label>

  <label>Sort by
    <select data-testid="sort-by" bind:value={view.sortBy}>
      {#each SORT_KEYS as k (k)}<option value={k}>{k}</option>{/each}
    </select>
  </label>

  <ul data-testid="people-list">
    {#each sorted as p (p.id)}
      <PersonRow person={p} claims={claimsOf(p.id)} onEdit={openEditor} />
    {/each}
  </ul>
</section>
