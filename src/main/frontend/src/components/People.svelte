<script lang="ts">
  import { people, GRADES, addPerson, updatePerson, money, claimedCents, type Person } from '../people.svelte';
  import { personDue } from '../rates.svelte';
  import { session } from '../session.svelte';
  import Claims from './Claims.svelte';

  let { sheet }: { sheet: string } = $props();

  let editingId = $state<number | null>(null);
  let name = $state('');
  let grade = $state<string>('A');
  let error = $state('');
  let saving = $state(false);
  let claimedTotal = $derived(money(people.list.reduce((sum, p) => sum + claimedCents(p), 0)));
  // The sheet's due-total: everyone's due-total added up, skipping those with no rate.
  let dueTotal = $derived(money(people.list.reduce((sum, p) => sum + (personDue(p, session.today) ?? 0), 0)));

  function shownDue(due: number | null): string {
    return due === null ? 'n/a' : money(due);
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    error = '';
  }

  function openEditor(p: Person): void {
    editingId = p.id;
    name = p.name;
    grade = p.grade;
    error = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    saving = true;
    try {
      if (editingId === null) await addPerson(sheet, name, grade);
      else await updatePerson(sheet, editingId, name, grade);
      reset();
    } catch (e) {
      error = (e as Error).message;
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
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p role="alert" data-testid="person-form-error">{error}</p>{/if}
  </form>

  <ul data-testid="person-list">
    {#each people.list as p (p.id)}
      <li data-testid="person-row-{p.id}">
        <span data-testid="person-name">{p.name}</span>
        <span data-testid="person-grade">{p.grade}</span>
        <span>claimed <span data-testid="person-claimed">{money(claimedCents(p))}</span></span>
        <span>due <span data-testid="person-due-total">{shownDue(personDue(p, session.today))}</span></span>
        <button type="button" data-testid="person-edit-{p.id}" onclick={() => openEditor(p)}>Edit</button>
        <Claims {sheet} person={p} />
      </li>
    {/each}
  </ul>
  <p>Claimed total <strong data-testid="rollup-claimed-total">{claimedTotal}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{dueTotal}</strong></p>
</section>
