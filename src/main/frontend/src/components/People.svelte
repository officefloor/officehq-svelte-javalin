<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { AMOUNT, claimMonths, dueCents, periodOf, claimedCents, monthDueCents, gradeOn, money, moneyOrNa, overdueClaims, people, personNamed, showTags, tagDueCents, useTags, personDueCents, personPeriodDueCents, personPeriodCarriedCents, retired, selection, sortedPeople, sheetAgedCents, sheetCutCents, sheetDueCents, sheetOpenCents, sheetOverdueCents, sheetSettledCents, view, type Claim, type Grade, type Person, type Plan } from '../people.svelte';
  import PersonRow from './PersonRow.svelte';
  import ColumnChooser from './ColumnChooser.svelte';
  import { HttpError, postJson } from '../api/http';

  const grades = $derived(people.grades);

  let name = $state('');
  let grade = $state<Grade>('A');
  /** The date the saved grade applies from; blank is the sheet's today. A new person's first grade applies from the beginning of time. */
  let gradeFrom = $state('');
  /** The person's own terms in days; blank is none. */
  let terms = $state('');
  /** The from-date of the terms; blank records them from the beginning of time. */
  let termsFrom = $state('');
  /** The person's contact; blank is none. */
  let contact = $state('');
  /** The person's tags, comma separated; blank is none. */
  let tags = $state('');
  let editingId = $state<number | null>(null);
  /** The version of the person the editor loaded: a save is refused if someone saved them since. */
  let editingVersion = 0;
  let formError = $state('');
  let saving = $state(false);

  const claimedTotal = $derived(money(people.list.reduce((sum, p) => sum + claimedCents(p), 0)));
  // A person whose grade has no rate (n/a) is skipped.
  const dueTotal = $derived(money(sheetDueCents()));

  const settledTotal = $derived(money(sheetSettledCents()));
  const openTotal = $derived(money(sheetOpenCents()));
  const cutTotal = $derived(money(sheetCutCents()));
  const aged = $derived(sheetAgedCents());

  const overdueCount = $derived(people.list.reduce((n, p) => n + overdueClaims(p).length, 0));
  const overdueTotal = $derived(money(sheetOverdueCents()));

  // Retired people are left out of the list unless show retired is on; their claims still count.
  // Shown in the order picked by sort-by; the list order itself (and so positions, rollups and
  // every action in list order) is not changed by it.
  // A restricted user sees only the people of the crews they lead or belong to (as the person with
  // their name) and that person themselves; every figure is still over everyone on the sheet.
  // A person they added on this screen stays shown until the sheet is loaded again.
  const visibleIds = $derived.by((): Set<number> | null => {
    if (people.role !== 'restricted') return null;
    const me = personNamed(session.user);
    const ids = new Set<number>(people.addedHere);
    if (!me) return ids;
    ids.add(me.id);
    for (const crew of people.crews) {
      if (crew.leadId === me.id || crew.members.some((m) => m.personId === me.id)) {
        if (crew.leadId !== null) ids.add(crew.leadId);
        for (const m of crew.members) ids.add(m.personId);
      }
    }
    return ids;
  });
  const listed = $derived(visibleIds === null ? people.list : people.list.filter((p) => visibleIds.has(p.id)));
  const shown = $derived(sortedPeople(view.showRetired ? listed : listed.filter((p) => !retired(p)), view.sortBy));

  /** A CSV value, quoted when it holds a comma, a quote or a line break (quotes inside doubled). */
  function csvValue(v: string): string {
    return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
  }

  /** Downloads every person (retired too), in list order, as CSV with the values the rows show. */
  function exportPeople(): void {
    const lines = ['name,grade,retired-from,due-total'];
    for (const p of people.list) {
      lines.push([p.name, gradeOn(p, session.today) ?? '', p.retiredFrom ?? '', moneyOrNa(personDueCents(p))]
        .map(csvValue).join(','));
    }
    download(lines, `people-${session.sheet}.csv`);
  }

  /** Starts a download of CSV lines (each ended by a line break) as the named file. */
  function download(lines: string[], file: string): void {
    const url = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/csv' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = file;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }

  /**
   * Downloads every claim as CSV with the values its row shows: people in list order (retired
   * too), each person's claims oldest first.
   */
  function exportClaims(): void {
    const lines = ['person,number,date,amount,due,status,period'];
    for (const p of people.list) {
      for (const c of [...p.claims].reverse()) {
        lines.push([p.name, c.number == null ? '' : String(c.number), c.date, c.amount,
          moneyOrNa(dueCents(c, p)), c.status, periodOf(c.dueBy)?.name ?? '']
          .map(csvValue).join(','));
      }
    }
    download(lines, `claims-${session.sheet}.csv`);
  }

  /**
   * Downloads each person's period figures as CSV with the values their row shows: people in list
   * order (retired too), each person's periods in the order they were added.
   */
  function exportPeriods(): void {
    const lines = ['person,period,figure,carried'];
    const periods = [...people.periods].sort((a, b) => a.id - b.id);
    for (const p of people.list) {
      for (const period of periods) {
        lines.push([p.name, period.name, money(personPeriodDueCents(p, period)),
          money(personPeriodCarriedCents(p, period))].map(csvValue).join(','));
      }
    }
    download(lines, `periods-${session.sheet}.csv`);
  }

  /** Puts a person as the store returned them into the list. */
  function update(saved: Person): void {
    const p = people.list.find((x) => x.id === saved.id);
    if (p) {
      p.name = saved.name;
      p.grade = saved.grade;
      p.grades = saved.grades;
      p.terms = saved.terms;
      p.baseTerms = saved.baseTerms;
      p.datedTerms = saved.datedTerms;
      p.contact = saved.contact;
      p.tags = saved.tags;
      p.aliases = saved.aliases;
      p.version = saved.version;
      p.statementCount = saved.statementCount;
      p.statedTotal = saved.statedTotal;
      p.statementDate = saved.statementDate;
      p.retiredFrom = saved.retiredFrom;
      p.retirements = saved.retirements;
      p.snapshots = saved.snapshots;
      p.statements = saved.statements;
      p.holds = saved.holds;
      p.flag = saved.flag;
      p.approver = saved.approver;
      p.held = saved.held;
      p.claims = saved.claims;
      p.patrons = saved.patrons;
    }
  }

  /** The stored person sent back with a refused edit (someone saved them since), if it was one. */
  function conflictOf(e: unknown): Person | undefined {
    if (!(e instanceof HttpError) || e.status !== 409) return undefined;
    const body = e.body as { conflict?: string; current?: Person } | undefined;
    return body?.conflict === 'version' ? body.current : undefined;
  }

  /** The counts of the last bulk open (null while none has run, or while one runs). */
  let bulkResult = $state<{ opened: number; refused: number } | null>(null);
  let bulkError = $state('');
  let bulkOpening = $state(false);

  /** Opens every selected claim that can be opened, in list order; the rest are refused. */
  async function bulkOpen(): Promise<void> {
    if (bulkOpening) return; // a second press before the first has answered
    bulkResult = null;
    bulkError = '';
    bulkOpening = true;
    try {
      const res = await postJson<{ opened: number; refused: number; claims: Claim[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/bulk-open`, { ids: selection.claims });
      for (const saved of res.claims) {
        const list = people.list.find((p) => p.id === saved.personId)?.claims;
        const i = list?.findIndex((x) => x.id === saved.id) ?? -1;
        if (list && i >= 0) list[i] = saved;
      }
      selection.claims = [];
      bulkResult = { opened: res.opened, refused: res.refused };
    } catch {
      bulkError = 'The selected claims could not be opened.';
    } finally {
      bulkOpening = false;
    }
  }

  /** The counts of the last bulk settle (null while none has run, or while one runs). */
  let settleResult = $state<{ settled: number; refused: number } | null>(null);
  let settleError = $state('');
  let bulkSettling = $state(false);

  /** Settles the selected claims in list order as the signed-in user: all of them, or none when any is refused. */
  async function bulkSettle(): Promise<void> {
    if (bulkSettling) return; // a second press before the first has answered
    settleResult = null;
    settleError = '';
    bulkSettling = true;
    try {
      const res = await postJson<{ settled: number; refused: number; claims: Claim[]; lastBatch?: number | null }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/bulk-settle`, { ids: selection.claims });
      for (const saved of res.claims) {
        const list = people.list.find((p) => p.id === saved.personId)?.claims;
        const i = list?.findIndex((x) => x.id === saved.id) ?? -1;
        if (list && i >= 0) list[i] = saved;
      }
      if (res.lastBatch !== undefined) people.lastBatch = res.lastBatch;
      selection.claims = [];
      settleResult = { settled: res.settled, refused: res.refused };
    } catch {
      settleError = 'The selected claims could not be settled.';
    } finally {
      bulkSettling = false;
    }
  }

  /** The person (an id, '' for none) the selected claims are moved to. */
  let bulkReassignTo = $state('');
  /** The counts of the last bulk move (null while none has run, or while one runs). */
  let reassignResult = $state<{ reassigned: number; refused: number } | null>(null);
  let reassignError = $state('');
  let bulkReassigning = $state(false);

  /** Moves every selected claim that can be moved to the chosen person, in list order. */
  async function bulkReassign(): Promise<void> {
    if (bulkReassigning) return; // a second press before the first has answered
    reassignResult = null;
    reassignError = '';
    if (bulkReassignTo === '') {
      reassignError = 'Choose the person to move the selected claims to.';
      return;
    }
    bulkReassigning = true;
    try {
      const res = await postJson<{ reassigned: number; refused: number; claims: Claim[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/bulk-reassign`,
        { ids: selection.claims, personId: Number(bulkReassignTo) });
      for (const saved of res.claims) {
        for (const p of people.list) p.claims = p.claims.filter((x) => x.id !== saved.id);
        people.list.find((p) => p.id === saved.personId)?.claims.unshift(saved);
      }
      selection.claims = [];
      reassignResult = { reassigned: res.reassigned, refused: res.refused };
    } catch {
      reassignError = 'The selected claims could not be moved.';
    } finally {
      bulkReassigning = false;
    }
  }

  /** The void reason (from the sheet's list, '' for none) the selected claims are voided with. */
  let bulkVoidReason = $state('');
  /** The counts of the last bulk void (null while none has run, or while one runs). */
  let voidResult = $state<{ voided: number; refused: number } | null>(null);
  let voidError = $state('');
  let bulkVoiding = $state(false);

  /** Voids every selected claim that can be voided, in list order, as the row's void would. */
  async function bulkVoid(): Promise<void> {
    if (bulkVoiding) return; // a second press before the first has answered
    voidResult = null;
    voidError = '';
    bulkVoiding = true;
    try {
      const reason = people.voidReasons.length > 0 && bulkVoidReason !== '' ? bulkVoidReason : undefined;
      const res = await postJson<{ voided: number; refused: number; claims: Claim[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/bulk-void`, { ids: selection.claims, reason });
      for (const saved of res.claims) {
        const list = people.list.find((p) => p.id === saved.personId)?.claims;
        const i = list?.findIndex((x) => x.id === saved.id) ?? -1;
        if (list && i >= 0) list[i] = saved;
      }
      if (reason !== undefined && res.voided > 0) {
        const r = people.voidReasons.find((x) => x.reason === reason);
        if (r) r.count += res.voided;
      }
      selection.claims = [];
      voidResult = { voided: res.voided, refused: res.refused };
    } catch {
      voidError = 'The selected claims could not be voided.';
    } finally {
      bulkVoiding = false;
    }
  }

  /** The date the selected claims are re-dated to. */
  let bulkRedateDate = $state('');
  /** The counts of the last bulk re-date (null while none has run, or while one runs). */
  let redateResult = $state<{ redated: number; refused: number } | null>(null);
  let redateError = $state('');
  let bulkRedating = $state(false);

  /** Re-dates every selected claim that can be re-dated to the typed date, in list order, as the row's re-date would. */
  async function bulkRedate(): Promise<void> {
    if (bulkRedating) return; // a second press before the first has answered
    redateResult = null;
    redateError = '';
    const date = bulkRedateDate.trim();
    if (date === '') {
      redateError = 'Type the date to re-date the selected claims to.';
      return;
    }
    bulkRedating = true;
    try {
      const res = await postJson<{ redated: number; refused: number; claims: Claim[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/bulk-redate`, { ids: selection.claims, date });
      for (const saved of res.claims) {
        const list = people.list.find((p) => p.id === saved.personId)?.claims;
        const i = list?.findIndex((x) => x.id === saved.id) ?? -1;
        if (list && i >= 0) list[i] = saved;
      }
      selection.claims = [];
      redateResult = { redated: res.redated, refused: res.refused };
    } catch (e) {
      redateError = e instanceof HttpError && e.status === 400
        ? 'Type the date as yyyy-MM-dd.'
        : 'The selected claims could not be re-dated.';
    } finally {
      bulkRedating = false;
    }
  }

  /** The grade and from-date (blank: the sheet's today) the bulk grade gives the selected people. */
  let bulkGradeValue = $state<Grade>('A');
  let bulkGradeFrom = $state('');
  /** How many people the last bulk grade changed (null while none has run, or while one runs). */
  let bulkGraded = $state<number | null>(null);
  let bulkGradeError = $state('');
  let bulkGrading = $state(false);

  /** Gives every selected person, in list order, the grade from the from-date, as the person form would. */
  async function bulkGrade(): Promise<void> {
    if (bulkGrading) return; // a second press before the first has answered
    bulkGraded = null;
    bulkGradeError = '';
    if (selection.people.length === 0) {
      bulkGradeError = 'Select at least one person.';
      return;
    }
    bulkGrading = true;
    try {
      const res = await postJson<{ changed: number; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/bulk-grade`,
        { ids: selection.people, grade: bulkGradeValue, from: bulkGradeFrom });
      for (const saved of res.people) update(saved);
      selection.people = [];
      bulkGradeFrom = '';
      bulkGraded = res.changed;
    } catch (e) {
      bulkGradeError = e instanceof HttpError && e.status === 400
        ? 'The selected people could not be given that grade (check the from-date).'
        : 'The selected people could not be given that grade.';
    } finally {
      bulkGrading = false;
    }
  }

  /** The date (blank: the sheet's today) the bulk retire retires the selected people from. */
  let bulkRetireDate = $state('');
  /** How many people the last bulk retire retired (null while none has run, or while one runs). */
  let bulkRetired = $state<number | null>(null);
  let bulkRetireError = $state('');
  let bulkRetiring = $state(false);

  /** Retires every selected person, in list order, from the date, as the row's retire would. */
  async function bulkRetire(): Promise<void> {
    if (bulkRetiring) return; // a second press before the first has answered
    bulkRetired = null;
    bulkRetireError = '';
    if (selection.people.length === 0) {
      bulkRetireError = 'Select at least one person.';
      return;
    }
    const d = bulkRetireDate.trim();
    if (d !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      bulkRetireError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    bulkRetiring = true;
    try {
      const res = await postJson<{ retired: number; people?: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/bulk-retire`,
        { ids: selection.people, date: d });
      for (const saved of res.people ?? []) update(saved);
      selection.people = [];
      bulkRetireDate = '';
      bulkRetired = res.retired;
    } catch (e) {
      bulkRetireError = e instanceof HttpError && e.status === 400
        ? 'The selected people could not be retired (check the date).'
        : 'The selected people could not be retired.';
    } finally {
      bulkRetiring = false;
    }
  }

  /** The from-date (blank: the sheet's today) and to-date (blank: no end) of the bulk hold. */
  let bulkHoldFrom = $state('');
  let bulkHoldTo = $state('');
  /** How many people the last bulk hold held (null while none has run, or while one runs). */
  let bulkHeld = $state<number | null>(null);
  let bulkHoldError = $state('');
  let bulkHolding = $state(false);

  /** Holds every selected person, in list order, from the from-date to the to-date, as the row's hold would. */
  async function bulkHold(): Promise<void> {
    if (bulkHolding) return; // a second press before the first has answered
    bulkHeld = null;
    bulkHoldError = '';
    if (selection.people.length === 0) {
      bulkHoldError = 'Select at least one person.';
      return;
    }
    const from = bulkHoldFrom.trim();
    const to = bulkHoldTo.trim();
    if ((from !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from)) || (to !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to))) {
      bulkHoldError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    bulkHolding = true;
    try {
      const res = await postJson<{ held: number; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/bulk-hold`,
        { ids: selection.people, from, to });
      for (const saved of res.people) update(saved);
      selection.people = [];
      bulkHoldFrom = '';
      bulkHoldTo = '';
      bulkHeld = res.held;
    } catch (e) {
      bulkHoldError = e instanceof HttpError && e.status === 400
        ? 'The selected people could not be held (check the dates).'
        : 'The selected people could not be held.';
    } finally {
      bulkHolding = false;
    }
  }

  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickSaving = $state(false);

  /** The quick-add bar: a DRAFT claim for the named person, who is added (grade A) when new. */
  async function quickAdd(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickSaving) return; // a second submit before the first has answered
    quickError = '';
    if (quickName.trim() === '') {
      quickError = 'Type a name.';
      return;
    }
    if (!AMOUNT.test(quickAmount.trim())) {
      quickError = 'Type an amount of 0.00 or more, with up to two decimals.';
      return;
    }
    quickSaving = true;
    try {
      const saved = await postJson<Person>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/quick-add`, { name: quickName, amount: quickAmount });
      if (people.list.some((p) => p.id === saved.id)) update(saved);
      else {
        people.list.push(saved);
        people.addedHere.push(saved.id);
      }
      quickName = '';
      quickAmount = '';
    } catch (e) {
      quickError = e instanceof HttpError && e.status === 409
        ? 'The claim could not be added (its due-by is in a closed period, its date after the person retired, or the name is taken).'
        : 'The claim could not be added.';
    } finally {
      quickSaving = false;
    }
  }

  let pasteText = $state('');
  let pasteError = $state('');
  /** How many lines the last paste put through (null while none has run, or while one runs). */
  let pasteAdded = $state<number | null>(null);
  let pasting = $state(false);

  /** The paste box: an OPEN claim per line of name,amount,date,note (a matching DRAFT updated and opened); all or nothing. */
  async function pasteClaims(event: SubmitEvent): Promise<void> {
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
      const res = await postJson<{ added: number; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/claims/paste`, { text: pasteText });
      for (const saved of res.people) update(saved);
      pasteText = '';
      pasteAdded = res.added;
    } catch {
      pasteError = 'The claims could not be added: every line needs a name on the sheet and an amount, date and note the claim form accepts, and a reference (a note ending \" #ref\") used nowhere else on the sheet; each claim must be one you may open (a note where one is needed, within its period cap), and a line matching a claim of the same person, date and note must match a draft.';
    } finally {
      pasting = false;
    }
  }

  let generateError = $state('');
  /** How many claims the last generate made (null while none has run, or while one runs). */
  let generated = $state<number | null>(null);
  let generating = $state(false);

  /** Makes every plan's DRAFT claims due by the sheet's today that it has not made yet. */
  async function generatePlans(): Promise<void> {
    if (generating) return; // a second press before the first has answered
    generateError = '';
    generated = null;
    generating = true;
    try {
      const res = await postJson<{ made: number; plans: Plan[]; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/plans/generate`, {});
      for (const saved of res.people) update(saved);
      people.plans = res.plans;
      generated = res.made;
    } catch {
      generateError = 'The plans\' claims could not be made.';
    } finally {
      generating = false;
    }
  }

  let importText = $state('');
  let importError = $state('');
  /** How many people the last import added (null while none has run, or while one runs). */
  let importAdded = $state<number | null>(null);
  let importUpdated = $state<number | null>(null);
  let importing = $state(false);

  /** The import box: a person per line of name,grade,terms,contact; all or nothing. */
  async function importPeople(event: SubmitEvent): Promise<void> {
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
      const res = await postJson<{ added: number; updated: number; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/people/import`, { text: importText });
      people.list = res.people;
      importText = '';
      importAdded = res.added;
      importUpdated = res.updated;
    } catch {
      importError = 'The people could not be imported: every line needs a name (a name already on the sheet updates that person), a grade of A, B or C, terms as a whole number of days or blank, and a contact used by no one else, with no name or contact repeated.';
    } finally {
      importing = false;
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

  function openEditor(p: Person): void {
    formError = '';
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeOn(p, session.today) ?? 'A';
    gradeFrom = '';
    // The terms from the beginning of time: a save leaving them and their from-date as they are
    // changes no terms.
    terms = p.baseTerms === null ? '' : String(p.baseTerms);
    termsFrom = '';
    contact = p.contact ?? '';
    tags = showTags(p);
  }

  function cancel(): void {
    formError = '';
    reset();
  }

  /** The message a refusal carried in its body, or ''. */
  function errorTitle(e: HttpError): string {
    const body = e.body as { title?: unknown } | undefined;
    return typeof body?.title === 'string' ? body.title : '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    if (name.trim() === '') {
      formError = 'Type a name.';
      return;
    }
    if (terms.trim() !== '' && !/^\d{1,4}$/.test(terms.trim())) {
      formError = 'Type the terms as a whole number of days, 0 or more, or leave them blank.';
      // Refused: nothing is saved, and the form goes back to adding a person.
      reset();
      return;
    }
    const base = `/api/sheets/${encodeURIComponent(session.sheet)}/people`;
    const id = editingId;
    saving = true;
    try {
      if (id === null) {
        const added = await postJson<Person>(base, { name, grade, gradeFrom, terms, termsFrom, contact, tags });
        people.list.push(added);
        people.addedHere.push(added.id);
        useTags(added);
      } else {
        const saved = await postJson<Person>(`${base}/${id}`, { name, grade, gradeFrom, terms, termsFrom, contact, tags, version: editingVersion });
        update(saved);
        useTags(saved);
      }
      reset();
    } catch (e) {
      const conflict = conflictOf(e);
      if (conflict && id !== null) {
        // Someone else saved this person since the editor loaded them: show what is stored now.
        update(conflict);
        if (editingId === id) {
          editingVersion = conflict.version;
          name = conflict.name;
          grade = gradeOn(conflict, session.today) ?? 'A';
          terms = conflict.baseTerms === null ? '' : String(conflict.baseTerms);
          termsFrom = '';
          contact = conflict.contact ?? '';
          tags = showTags(conflict);
        }
        formError = 'Someone else saved this person meanwhile; their values are shown. Save again to overwrite.';
        return;
      }
      formError = e instanceof HttpError && e.status === 409
        ? (errorTitle(e).includes('contact') ? 'That contact is already in use.' : 'That name is already in use.')
        : e instanceof HttpError && e.status === 400 && id !== null
          ? 'The person could not be saved (check the grade and terms from-dates).'
          : id === null ? 'The person could not be added.' : 'The person could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="people">
  <h2>People</h2>
  <p>Claimed total <strong data-testid="rollup-claimed-total">{fig(claimedTotal)}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{fig(dueTotal)}</strong></p>
  <p>Overdue <strong data-testid="rollup-overdue-count">{overdueCount}</strong>,
    totalling <strong data-testid="rollup-overdue-total">{fig(overdueTotal)}</strong></p>
  <p>Settled total <strong data-testid="rollup-settled-total">{fig(settledTotal)}</strong>,
    open total <strong data-testid="rollup-open-total">{fig(openTotal)}</strong></p>
  <p>Cut total <strong data-testid="rollup-cut-total">{fig(cutTotal)}</strong></p>
  <p>Open dues by age: 0 to 30 days <strong data-testid="rollup-aged-0-30">{fig(money(aged.d0to30))}</strong>,
    31 to 60 days <strong data-testid="rollup-aged-31-60">{fig(money(aged.d31to60))}</strong>,
    61 days or more <strong data-testid="rollup-aged-61">{fig(money(aged.d61))}</strong></p>
  {#if claimMonths().length > 0}
    <p data-testid="month-totals">Due by month:
      {#each claimMonths() as month (month)}
        <span>{month} <strong data-testid="month-{month}-due-total">{fig(money(monthDueCents(month)))}</strong></span>
      {/each}
    </p>
  {/if}
  {#if people.tags.length > 0}
    <p data-testid="tag-totals">Due by tag:
      {#each people.tags as tag (tag)}
        <span>{tag} <strong data-testid="tag-{tag}-due-total">{fig(money(tagDueCents(tag)))}</strong></span>
      {/each}
    </p>
  {/if}

  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Grade from
      <input type="date" data-testid="person-form-grade-from" bind:value={gradeFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms (days, blank for none)
      <input data-testid="person-form-terms" bind:value={terms} oninput={() => (formError = '')} />
    </label>
    <label>
      Terms from (blank for always)
      <input type="date" data-testid="person-form-terms-from" bind:value={termsFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      Contact (blank for none)
      <input data-testid="person-form-contact" bind:value={contact} oninput={() => (formError = '')} />
    </label>
    <label>
      Tags
      <input data-testid="person-form-tags" bind:value={tags} placeholder="comma separated" oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={cancel}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error">{formError}</p>{/if}
  </form>

  <form data-testid="quick-add" onsubmit={quickAdd}>
    <label>
      Name
      <input data-testid="quick-name" bind:value={quickName} oninput={() => (quickError = '')} />
    </label>
    <label>
      Amount
      <input data-testid="quick-amount" bind:value={quickAmount} oninput={() => (quickError = '')} />
    </label>
    <button type="submit" data-testid="quick-submit" disabled={quickSaving}>Quick add</button>
    {#if quickError}<p data-testid="quick-error">{quickError}</p>{/if}
  </form>

  <form data-testid="paste-box" onsubmit={pasteClaims}>
    <label>
      Paste claims (name,amount,date,note per line; end the note with " #ref" for a reference)
      <textarea data-testid="paste-claims" rows="4" bind:value={pasteText} oninput={() => (pasteError = '')}></textarea>
    </label>
    <button type="submit" data-testid="paste-submit" disabled={pasting}>Add claims</button>
    {#if pasteAdded !== null}Went through <strong data-testid="paste-added">{pasteAdded}</strong>{/if}
    {#if pasteError}<p data-testid="paste-error">{pasteError}</p>{/if}
  </form>

  <p>
    <button type="button" data-testid="plan-generate" disabled={generating} onclick={generatePlans}>Generate plans' claims</button>
    {#if generated !== null}Made <strong data-testid="plan-generated-count">{generated}</strong>{/if}
    {#if generateError}<span data-testid="plan-generate-error">{generateError}</span>{/if}
  </p>

  <form data-testid="import-box" onsubmit={importPeople}>
    <label>
      Import people (name,grade,terms,contact per line; terms and contact may be left out)
      <textarea data-testid="import-people" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-submit" disabled={importing}>Import people</button>
    {#if importAdded !== null}Added <strong data-testid="import-added">{importAdded}</strong>{/if}
    {#if importUpdated !== null}, updated <strong data-testid="import-updated">{importUpdated}</strong>{/if}
    {#if importError}<p data-testid="import-error">{importError}</p>{/if}
  </form>

  <button type="button" data-testid="export-people" onclick={exportPeople}>Export people (CSV)</button>
  <button type="button" data-testid="export-claims" onclick={exportClaims}>Export claims (CSV)</button>
  <button type="button" data-testid="export-periods" onclick={exportPeriods}>Export periods (CSV)</button>

  <div>
    <button type="button" data-testid="bulk-open" disabled={bulkOpening} onclick={bulkOpen}>
      Open selected ({selection.claims.length})
    </button>
    {#if bulkResult}
      Opened <strong data-testid="bulk-opened">{bulkResult.opened}</strong>,
      refused <strong data-testid="bulk-refused">{bulkResult.refused}</strong>
    {/if}
    {#if bulkError}<span data-testid="bulk-open-error">{bulkError}</span>{/if}
  </div>

  <div>
    <button type="button" data-testid="bulk-settle" disabled={bulkSettling} onclick={bulkSettle}>
      Settle selected ({selection.claims.length})
    </button>
    Last batch <strong data-testid="bulk-settle-batch">{people.lastBatch ?? ''}</strong>
    {#if settleResult}
      Settled <strong data-testid="bulk-settled">{settleResult.settled}</strong>,
      refused <strong data-testid="bulk-settle-refused">{settleResult.refused}</strong>
    {/if}
    {#if settleError}<span data-testid="bulk-settle-error">{settleError}</span>{/if}
  </div>

  <div>
    <label>
      Move selected claims to
      <select data-testid="bulk-reassign-to" bind:value={bulkReassignTo} onchange={() => (reassignError = '')}>
        <option value="">Choose a person…</option>
        {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="bulk-reassign" disabled={bulkReassigning} onclick={bulkReassign}>
      Move selected ({selection.claims.length})
    </button>
    {#if reassignResult}
      Moved <strong data-testid="bulk-reassigned">{reassignResult.reassigned}</strong>,
      refused <strong data-testid="bulk-reassign-refused">{reassignResult.refused}</strong>
    {/if}
    {#if reassignError}<span data-testid="bulk-reassign-error">{reassignError}</span>{/if}
  </div>

  <div>
    {#if people.voidReasons.length > 0}
      <label>
        Void reason
        <select data-testid="bulk-void-reason" bind:value={bulkVoidReason} onchange={() => (voidError = '')}>
          <option value="">Choose a reason…</option>
          {#each people.voidReasons as r (r.reason)}<option value={r.reason}>{r.reason}</option>{/each}
        </select>
      </label>
    {/if}
    <button type="button" data-testid="bulk-void" disabled={bulkVoiding} onclick={bulkVoid}>
      Void selected ({selection.claims.length})
    </button>
    {#if voidResult}
      Voided <strong data-testid="bulk-voided">{voidResult.voided}</strong>,
      refused <strong data-testid="bulk-void-refused">{voidResult.refused}</strong>
    {/if}
    {#if voidError}<span data-testid="bulk-void-error">{voidError}</span>{/if}
  </div>

  <div>
    <label>
      Re-date selected claims to
      <input type="date" data-testid="bulk-redate-date" bind:value={bulkRedateDate} oninput={() => (redateError = '')} />
    </label>
    <button type="button" data-testid="bulk-redate" disabled={bulkRedating} onclick={bulkRedate}>
      Re-date selected ({selection.claims.length})
    </button>
    {#if redateResult}
      Re-dated <strong data-testid="bulk-redated">{redateResult.redated}</strong>,
      refused <strong data-testid="bulk-redate-refused">{redateResult.refused}</strong>
    {/if}
    {#if redateError}<span data-testid="bulk-redate-error">{redateError}</span>{/if}
  </div>

  <div>
    <label>
      Grade selected people
      <select data-testid="bulk-grade" bind:value={bulkGradeValue} onchange={() => (bulkGradeError = '')}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      from
      <input type="date" data-testid="bulk-grade-from" bind:value={bulkGradeFrom} oninput={() => (bulkGradeError = '')} />
    </label>
    <button type="button" data-testid="bulk-grade-apply" disabled={bulkGrading} onclick={bulkGrade}>
      Grade selected ({selection.people.length})
    </button>
    {#if bulkGraded !== null}Changed <strong data-testid="bulk-graded">{bulkGraded}</strong>{/if}
    {#if bulkGradeError}<span data-testid="person-error">{bulkGradeError}</span>{/if}
  </div>

  <div>
    <label>
      Retire selected people from
      <input type="date" data-testid="bulk-retire-date" bind:value={bulkRetireDate} oninput={() => (bulkRetireError = '')} />
    </label>
    <button type="button" data-testid="bulk-retire" disabled={bulkRetiring} onclick={bulkRetire}>
      Retire selected ({selection.people.length})
    </button>
    {#if bulkRetired !== null}Retired <strong data-testid="bulk-retired">{bulkRetired}</strong>{/if}
    {#if bulkRetireError}<span data-testid="person-error">{bulkRetireError}</span>{/if}
  </div>

  <div>
    <label>
      Hold selected people from
      <input type="date" data-testid="bulk-hold-from" bind:value={bulkHoldFrom} oninput={() => (bulkHoldError = '')} />
    </label>
    <label>
      to
      <input type="date" data-testid="bulk-hold-to" bind:value={bulkHoldTo} oninput={() => (bulkHoldError = '')} />
    </label>
    <button type="button" data-testid="bulk-hold" disabled={bulkHolding} onclick={bulkHold}>
      Hold selected ({selection.people.length})
    </button>
    {#if bulkHeld !== null}Held <strong data-testid="bulk-held">{bulkHeld}</strong>{/if}
    {#if bulkHoldError}<span data-testid="person-error">{bulkHoldError}</span>{/if}
  </div>

  <label>
    <input type="checkbox" data-testid="show-retired" bind:checked={view.showRetired} />
    Show retired
  </label>

  <label>
    Sort by
    <select data-testid="sort-by" bind:value={view.sortBy}>
      <option value="added">added</option>
      <option value="name">name</option>
      <option value="grade">grade</option>
      <option value="due-total">due-total</option>
    </select>
  </label>

  <ColumnChooser />

  {#if shown.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead><tr><th></th><th>Name</th><th>Move</th><th>Grade</th><th>Set grade</th><th>Terms</th><th>Contact</th><th>Tags</th><th>Aliases</th><th>Came from</th><th>Clashing</th><th></th><th>Claimed</th><th>Due</th><th>By period</th><th>Excess</th><th>Cut total</th><th>Settled</th><th>Open</th><th>Open claims</th><th>Settled claims</th><th>Statements</th><th>Last stated</th><th>Stated on</th><th>Retired</th><th>Retired from</th><th>Past retirements</th><th>Snapshots</th><th>Statement lines</th><th>Timeline</th><th>Active</th><th>Hold</th><th>Flag</th><th>Approver</th><th>Patrons</th><th>Backing</th><th></th><th>Plans</th><th></th><th></th><th></th><th></th><th></th></tr></thead>
      {#each shown as p (p.id)}
        <PersonRow person={p} onEdit={openEditor} onSaved={update} />
      {/each}
    </table>
  {/if}
</section>
