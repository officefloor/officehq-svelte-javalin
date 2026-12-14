<script lang="ts">
  import { HttpError } from '../api/http';
  import { people, peopleView, isRetired, addPerson, updatePerson, takeStatement, retirePerson, toggleHold, addPatron, StaleEdit, GRADES, gradeOn, type Grade, type Person } from '../people.svelte';
  import { claims, claimsOf, claimedCents, cents, counts, overdue, money } from '../claims.svelte';
  import { claimDueCents, dueText, rateOn } from '../rates.svelte';
  import { session } from '../session.svelte';
  import PersonClaims from './PersonClaims.svelte';
  import QuickAdd from './QuickAdd.svelte';

  let { sheet }: { sheet: string } = $props();

  let editingId = $state<number | null>(null);
  /** The version of the person the editor loaded. */
  let editingVersion = $state(0);
  let name = $state('');
  let grade = $state<Grade>('A');
  /** The date the form's grade applies from; blank takes the sheet's today. */
  let gradeFrom = $state('');
  let error = $state('');
  let saving = $state(false);
  /** A refused row action, per person id; cleared by the next action on that row. */
  let personErrors = $state<Record<number, string>>({});

  async function statement(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await takeStatement(sheet, p.id);
    } catch {
      personErrors[p.id] = 'Could not take that statement.';
    }
  }

  async function hold(p: Person): Promise<void> {
    delete personErrors[p.id];
    try {
      await toggleHold(sheet, p.id);
    } catch {
      personErrors[p.id] = p.held ? 'Could not release that person.' : 'Could not hold that person.';
    }
  }

  /** The patron picked on each row (a person id), and a refused patron add per person id. */
  let patronPicks = $state<Record<number, string>>({});
  let patronErrors = $state<Record<number, string>>({});

  /** The people a person may still name as a patron: everyone else not already their patron. */
  const patronChoices = (p: Person): Person[] =>
    people.list.filter((x) => x.id !== p.id && !p.patronIds.includes(x.id));

  const byName = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);
  /** A person's patrons' names, sorted. */
  const patronNames = (p: Person): string[] =>
    p.patronIds
      .map((id) => people.list.find((x) => x.id === id)?.name)
      .filter((n): n is string => n !== undefined)
      .sort(byName);
  /** A person's backing: their patrons' due-totals added up, skipping n/a (0 with no patrons). */
  const backing = (p: Person): number =>
    p.patronIds.reduce((sum, id) => {
      const patron = people.list.find((x) => x.id === id);
      return sum + (patron ? (personDue(patron) ?? 0) : 0);
    }, 0);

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

  /** The retire-from date typed on each row (blank: the sheet's today). */
  let retireDates = $state<Record<number, string>>({});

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

  /** The people listed: everyone, or only those not retired unless retired people are shown.
   *  Totals always count everyone. */
  /** The grade in force on the sheet's today. */
  const gradeNow = (p: Person): Grade =>
    (session.today === null ? null : gradeOn(p.grades, session.today)) ?? p.grade;

  const shownPeople = $derived(peopleView.showRetired ? people.list : people.list.filter((p) => !isRetired(p)));

  const claimedTotal = $derived(claims.list.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0));
  /**
   * A person's due-total: the sum of the already-rounded figures of their claims that count (0 with
   * none). n/a when their grade in force on the sheet's today has no rate in force then, unless a
   * settled or stated claim, or one whose figure comes from another grade, keeps a figure: then the
   * sum of the figures there are.
   */
  const personDue = (p: Person): number | null => {
    const counted = claimsOf(p.id).filter(counts);
    const figures = counted.map((c) => claimDueCents(c, p.grades)).filter((f): f is number => f !== null);
    const sum = figures.reduce((a, b) => a + b, 0);
    const today = session.today;
    const noRateToday = today === null || rateOn(gradeNow(p), today) === null;
    // a figure fixed, or worked out under a grade other than the one in force today, keeps a figure
    const keeps = (c: (typeof counted)[number]): boolean =>
      (c.status === 'SETTLED' && c.settledDue !== null) || c.statedDue !== null
      || (today !== null && claimDueCents(c, p.grades) !== null && gradeOn(p.grades, c.date) !== gradeOn(p.grades, today));
    if (noRateToday && !counted.some(keeps)) return null;
    return sum;
  };
  /** A person's overdue claims that count, and the sum of their dues (skipping n/a). */
  const personOverdue = (p: Person): { count: number; total: number } => {
    const list = claimsOf(p.id).filter((c) => counts(c) && overdue(c));
    const total = list.reduce((sum, c) => sum + (claimDueCents(c, p.grades) ?? 0), 0);
    return { count: list.length, total };
  };
  const overdueTotals = $derived(
    people.list.reduce(
      (acc, p) => {
        const o = personOverdue(p);
        return { count: acc.count + o.count, total: acc.total + o.total };
      },
      { count: 0, total: 0 },
    ),
  );
  /** The sheet's due-total: everyone's due-total added up, skipping n/a. */
  const dueTotal = $derived(people.list.reduce((sum, p) => sum + (personDue(p) ?? 0), 0));

  function openEditor(p: Person): void {
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeNow(p);
    gradeFrom = '';
    error = '';
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    gradeFrom = '';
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
    saving = true;
    try {
      if (editingId === null) await addPerson(sheet, name, grade);
      else await updatePerson(sheet, editingId, name, grade, gradeFrom.trim(), editingVersion);
      reset();
    } catch (e) {
      if (e instanceof StaleEdit) {
        // the editor now shows (and holds) the person as it is stored
        editingVersion = e.current.version;
        name = e.current.name;
        grade = gradeNow(e.current);
        error = 'Someone else saved this person meanwhile; the form now shows their values.';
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
  <label>
    <input type="checkbox" data-testid="show-retired" bind:checked={peopleView.showRetired} />
    Show retired
  </label>
  {#if people.list.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead>
        <tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th>Overdue</th><th>Overdue due</th><th>Statements</th><th>Last stated</th><th>Stated on</th><th>Retired</th><th>Retired from</th><th>Hold</th><th>Patrons</th><th>Backing</th><th></th><th>Claims</th></tr>
      </thead>
      <tbody>
        {#each shownPeople as p (p.id)}
          <tr data-testid="person-row-{p.id}">
            <td data-testid="person-name">{p.name}</td>
            <td data-testid="person-grade">{gradeNow(p)}</td>
            <td data-testid="person-claimed">{money(claimedCents(p.id))}</td>
            <td data-testid="person-due-total">{dueText(personDue(p))}</td>
            <td data-testid="person-overdue-count">{personOverdue(p).count}</td>
            <td data-testid="person-overdue-total">{money(personOverdue(p).total)}</td>
            <td data-testid="person-statement-count">{p.statementCount}</td>
            <td data-testid="person-stated-total">{p.statedTotal ?? ''}</td>
            <td data-testid="person-statement-date">{p.statementDate ?? ''}</td>
            <td data-testid="person-retired">{isRetired(p) ? 'yes' : 'no'}</td>
            <td data-testid="person-retired-from">{p.retiredFrom ?? ''}</td>
            <td data-testid="person-hold">{p.held ? 'yes' : 'no'}</td>
            <td data-testid="person-patrons">{patronNames(p).join(', ')}</td>
            <td data-testid="person-backing">{money(backing(p))}</td>
            <td>
              <button type="button" data-testid="person-edit-{p.id}" onclick={() => { delete personErrors[p.id]; openEditor(p); }}>Edit</button>
              <button type="button" data-testid="person-statement" onclick={() => statement(p)}>Statement</button>
              <input
                data-testid="person-retire-date"
                placeholder="yyyy-mm-dd"
                bind:value={retireDates[p.id]}
                oninput={() => delete personErrors[p.id]}
              />
              <button type="button" data-testid="person-retire" onclick={() => retire(p)}>Retire</button>
              <button type="button" data-testid="person-hold-toggle" onclick={() => hold(p)}>{p.held ? 'Release' : 'Hold'}</button>
              <select
                data-testid="person-patron-select"
                bind:value={patronPicks[p.id]}
                onchange={() => delete patronErrors[p.id]}
              >
                <option value="">Patron…</option>
                {#each patronChoices(p) as x (x.id)}<option value={String(x.id)}>{x.name}</option>{/each}
              </select>
              <button type="button" data-testid="person-patron-add" onclick={() => patron(p)}>Add patron</button>
              {#if patronErrors[p.id]}<p data-testid="person-patron-error" role="alert">{patronErrors[p.id]}</p>{/if}
              {#if personErrors[p.id]}<p data-testid="person-error" role="alert">{personErrors[p.id]}</p>{/if}
            </td>
            <td><PersonClaims {sheet} personId={p.id} grades={p.grades} /></td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  <p>Claimed total <strong data-testid="rollup-claimed-total">{money(claimedTotal)}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{money(dueTotal)}</strong></p>
  <p>Overdue <strong data-testid="rollup-overdue-count">{overdueTotals.count}</strong>,
    due <strong data-testid="rollup-overdue-total">{money(overdueTotals.total)}</strong></p>

  <form data-testid="person-form" onsubmit={submit}>
    <h4>{editingId === null ? 'Add a person' : 'Edit person'}</h4>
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
      <input data-testid="person-form-grade-from" placeholder="yyyy-mm-dd" bind:value={gradeFrom} oninput={() => (error = '')} />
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
