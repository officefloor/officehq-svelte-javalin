<script lang="ts">
  import { HttpError } from '../api/http';
  import { session } from '../session.svelte';
  import { people, loadPeople, addPerson, updatePerson, GRADES, type Grade, type Person } from '../people.svelte';
  import { claims, loadClaims, claimsOf, sumAmounts } from '../claims.svelte';
  import { loadRates, rateOf, dueCents, showDue } from '../rates.svelte';
  import PersonRow from './PersonRow.svelte';
  import Rates from './Rates.svelte';

  const claimedTotal = $derived(sumAmounts(claims.list));

  // Everyone's due-total added up; a person whose grade has no rate is skipped.
  const dueTotal = $derived.by(() => {
    let cents = 0n;
    for (const p of people.list) {
      cents += dueCents(sumAmounts(claimsOf(p.id)), rateOf(p.grade)) ?? 0n;
    }
    return showDue(cents);
  });

  let editingId = $state<number | null>(null);
  let name = $state('');
  let grade = $state<Grade>('A');
  let formError = $state('');

  // Every load of a sheet (including re-loading the same one) re-reads its people.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    reset();
    Promise.all([loadClaims(sheet), loadPeople(sheet), loadRates(sheet)])
      .catch(() => (formError = 'Could not read the people on this sheet.'));
  });

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    formError = '';
  }

  function openEditor(p: Person): void {
    editingId = p.id;
    name = p.name;
    grade = p.grade;
    formError = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    if (!name.trim()) {
      formError = 'A name is required.';
      return;
    }
    try {
      if (editingId === null) {
        await addPerson(name, grade);
      } else {
        await updatePerson(editingId, name, grade);
      }
      reset();
    } catch (e) {
      if (e instanceof HttpError && e.status === 409) {
        formError = 'That name is already in use on this sheet.';
        return;
      }
      formError = editingId === null ? 'Could not add the person.' : 'Could not save the person.';
    }
  }
</script>

<Rates />

<section data-testid="people">
  <h2>People</h2>
  <form data-testid="person-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Name <input data-testid="person-form-name" bind:value={name} /></label>
    <label>Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="person-form-submit">{editingId === null ? 'Add person' : 'Save'}</button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error" role="alert">{formError}</p>{/if}
  </form>

  <p>Claimed total: <strong data-testid="rollup-claimed-total">{claimedTotal}</strong></p>
  <p>Due total: <strong data-testid="rollup-due-total">{dueTotal}</strong></p>

  <ul data-testid="people-list">
    {#each people.list as p (p.id)}
      <PersonRow person={p} claims={claimsOf(p.id)} onEdit={openEditor} />
    {/each}
  </ul>
</section>
