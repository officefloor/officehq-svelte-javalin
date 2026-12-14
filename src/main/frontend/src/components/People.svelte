<script lang="ts">
  import { HttpError } from '../api/http';
  import { people, addPerson, updatePerson, takeStatement, StaleEdit, GRADES, type Grade, type Person } from '../people.svelte';
  import { claims, claimsOf, claimedCents, cents, counts, money } from '../claims.svelte';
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

  const claimedTotal = $derived(claims.list.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0));
  /**
   * A person's due-total: the sum of the already-rounded figures of their claims that count (0 with
   * none). n/a when their grade has no rate in force on the sheet's today, unless a settled or
   * stated claim keeps a figure: then the sum of the figures there are.
   */
  const personDue = (p: Person): number | null => {
    const counted = claimsOf(p.id).filter(counts);
    const figures = counted.map((c) => claimDueCents(c, p.grade)).filter((f): f is number => f !== null);
    const sum = figures.reduce((a, b) => a + b, 0);
    const noRateToday = session.today === null || rateOn(p.grade, session.today) === null;
    if (noRateToday && !counted.some((c) => (c.status === 'SETTLED' && c.settledDue !== null) || c.statedDue !== null)) return null;
    return sum;
  };
  /** The sheet's due-total: everyone's due-total added up, skipping n/a. */
  const dueTotal = $derived(people.list.reduce((sum, p) => sum + (personDue(p) ?? 0), 0));

  function openEditor(p: Person): void {
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = p.grade;
    error = '';
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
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
    saving = true;
    try {
      if (editingId === null) await addPerson(sheet, name, grade);
      else await updatePerson(sheet, editingId, name, grade, editingVersion);
      reset();
    } catch (e) {
      if (e instanceof StaleEdit) {
        // the editor now shows (and holds) the person as it is stored
        editingVersion = e.current.version;
        name = e.current.name;
        grade = e.current.grade;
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
  {#if people.list.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead>
        <tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th>Statements</th><th>Last stated</th><th>Stated on</th><th></th><th>Claims</th></tr>
      </thead>
      <tbody>
        {#each people.list as p (p.id)}
          <tr data-testid="person-row-{p.id}">
            <td data-testid="person-name">{p.name}</td>
            <td data-testid="person-grade">{p.grade}</td>
            <td data-testid="person-claimed">{money(claimedCents(p.id))}</td>
            <td data-testid="person-due-total">{dueText(personDue(p))}</td>
            <td data-testid="person-statement-count">{p.statementCount}</td>
            <td data-testid="person-stated-total">{p.statedTotal ?? ''}</td>
            <td data-testid="person-statement-date">{p.statementDate ?? ''}</td>
            <td>
              <button type="button" data-testid="person-edit-{p.id}" onclick={() => { delete personErrors[p.id]; openEditor(p); }}>Edit</button>
              <button type="button" data-testid="person-statement" onclick={() => statement(p)}>Statement</button>
              {#if personErrors[p.id]}<p data-testid="person-error" role="alert">{personErrors[p.id]}</p>{/if}
            </td>
            <td><PersonClaims {sheet} personId={p.id} grade={p.grade} /></td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  <p>Claimed total <strong data-testid="rollup-claimed-total">{money(claimedTotal)}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{money(dueTotal)}</strong></p>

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
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
