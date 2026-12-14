<script lang="ts">
  import { HttpError } from '../api/http';
  import { people, addPerson, updatePerson, GRADES, type Grade, type Person } from '../people.svelte';
  import { claims, claimedCents, cents, counts, money } from '../claims.svelte';
  import { dueCents, dueText } from '../rates.svelte';
  import { session } from '../session.svelte';
  import PersonClaims from './PersonClaims.svelte';

  let { sheet }: { sheet: string } = $props();

  let editingId = $state<number | null>(null);
  let name = $state('');
  let grade = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);

  const claimedTotal = $derived(claims.list.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0));
  /**
   * A person's due-total: their claimed times their grade's rate in force on the sheet's today / 100,
   * rounded; null with no rate in force.
   */
  const personDue = (p: Person): number | null =>
    session.today === null ? null : dueCents(claimedCents(p.id), p.grade, session.today);
  /** The sheet's due-total: everyone's due-total added up, skipping n/a. */
  const dueTotal = $derived(people.list.reduce((sum, p) => sum + (personDue(p) ?? 0), 0));

  function openEditor(p: Person): void {
    editingId = p.id;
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
    error = '';
    if (name.trim() === '') {
      error = 'A person needs a name.';
      return;
    }
    saving = true;
    try {
      if (editingId === null) await addPerson(sheet, name, grade);
      else await updatePerson(sheet, editingId, name, grade);
      reset();
    } catch (e) {
      if (e instanceof HttpError && e.status === 409) error = 'That name is already in use on this sheet.';
      else error = editingId === null ? 'Could not add that person.' : 'Could not save that person.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="people">
  <h3>People</h3>
  {#if people.list.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead>
        <tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th></th><th>Claims</th></tr>
      </thead>
      <tbody>
        {#each people.list as p (p.id)}
          <tr data-testid="person-row-{p.id}">
            <td data-testid="person-name">{p.name}</td>
            <td data-testid="person-grade">{p.grade}</td>
            <td data-testid="person-claimed">{money(claimedCents(p.id))}</td>
            <td data-testid="person-due-total">{dueText(personDue(p))}</td>
            <td>
              <button type="button" data-testid="person-edit-{p.id}" onclick={() => openEditor(p)}>Edit</button>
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
