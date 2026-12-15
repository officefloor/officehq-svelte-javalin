<script lang="ts">
  import { HttpError } from '../api/http';
  import { people, loadPeople, addPerson, updatePerson, takeStatement, GRADES, type Grade, type Person } from '../people.svelte';
  import { claims, cents, counts, claimedOf, claimsOf, money } from '../claims.svelte';
  import { dueTotalCents, NA } from '../rates.svelte';
  import { session } from '../session.svelte';
  import PersonClaims from './PersonClaims.svelte';

  const claimedTotal = $derived(claims.list.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0));

  /** A person's due-total in cents: the sum of their counted claims' figures; null (n/a) when their
   *  grade has no rate on the sheet's today and no settled claim keeps a figure. */
  function dueTotalOf(p: Person): number | null {
    return dueTotalCents(claimsOf(p.id), p.grade, session.today);
  }

  function shownDue(d: number | null): string {
    return d === null ? NA : money(d);
  }

  // The sheet's due-total: everyone's due-total added up, skipping those that are n/a.
  const dueTotal = $derived(people.list.reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0));

  let editingId = $state<number | null>(null);
  let editingVersion = 0; // the version of the person the editor loaded
  let submitting = false; // a submit is waiting for its answer: a second one is dropped
  let name = $state('');
  let grade = $state<Grade>('A');
  let error = $state('');

  // The person whose last row action (a statement) was refused, and why.
  let rowError = $state<{ id: number; message: string } | null>(null);
  let stating = false; // a statement is waiting for its answer: a second press is dropped

  async function statement(p: Person): Promise<void> {
    if (stating) return;
    rowError = null;
    stating = true;
    try {
      await takeStatement(p.id);
    } catch {
      rowError = { id: p.id, message: 'The statement could not be taken.' };
    } finally {
      stating = false;
    }
  }

  function openEditor(p: Person): void {
    rowError = null;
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
    if (submitting) return;
    error = '';
    if (name.trim() === '') {
      error = 'A name is required.';
      return;
    }
    submitting = true;
    try {
      if (editingId === null) await addPerson(name, grade);
      else await updatePerson(editingId, editingVersion, name, grade);
      reset();
    } catch (e) {
      if (e instanceof HttpError && e.status === 412) await showCurrent();
      else if (e instanceof HttpError && e.status === 409) error = 'That name is already in use on this sheet.';
      else error = editingId === null ? 'The person could not be added.' : 'The person could not be saved.';
    } finally {
      submitting = false;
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
    <button type="submit" data-testid="person-form-submit">{editingId === null ? 'Add person' : 'Save person'}</button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>

  <table data-testid="people-list">
    <thead><tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th>Statements</th><th>Stated</th><th>Stated on</th><th></th><th>Claims</th></tr></thead>
    <tbody>
      {#each people.list as p (p.id)}
        <tr data-testid="person-row-{p.id}">
          <td data-testid="person-name" style="white-space: pre">{p.name}</td>
          <td data-testid="person-grade">{p.grade}</td>
          <td data-testid="person-claimed">{money(claimedOf(p.id))}</td>
          <td data-testid="person-due-total">{shownDue(dueTotalOf(p))}</td>
          <td data-testid="person-statement-count">{p.statements.count}</td>
          <td data-testid="person-stated-total">{p.statements.dueTotal ?? ''}</td>
          <td data-testid="person-statement-date">{p.statements.date ?? ''}</td>
          <td>
            <button type="button" data-testid="person-edit-{p.id}" onclick={() => openEditor(p)}>Edit</button>
            <button type="button" data-testid="person-statement" onclick={() => statement(p)}>Statement</button>
            {#if rowError?.id === p.id}<p data-testid="person-error" role="alert">{rowError.message}</p>{/if}
          </td>
          <td><PersonClaims personId={p.id} grade={p.grade} /></td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Claimed total <strong data-testid="rollup-claimed-total">{money(claimedTotal)}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{money(dueTotal)}</strong></p>
</section>
