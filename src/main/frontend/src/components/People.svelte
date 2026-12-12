<script lang="ts">
  import { HttpError } from '../api/http';
  import { people, addPerson, updatePerson, GRADES, type Grade, type Person } from '../state/people.svelte';
  import { claimedBy, claimedTotal } from '../state/claims.svelte';
  import { personDue, dueTotal } from '../state/rates.svelte';
  import PersonClaims from './PersonClaims.svelte';

  let name = $state('');
  let grade = $state<Grade>('A');
  let editingId = $state<number | null>(null);
  let error = $state('');

  function reset(): void {
    name = '';
    grade = 'A';
    editingId = null;
  }

  function openEditor(person: Person): void {
    error = '';
    editingId = person.id;
    name = person.name;
    grade = person.grade;
  }

  function cancel(): void {
    error = '';
    reset();
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    const trimmed = name.trim();
    if (!trimmed) {
      error = 'Type a name for the person.';
      return;
    }
    const key = trimmed.toLowerCase();
    if (people.list.some((p) => p.id !== editingId && p.name.trim().toLowerCase() === key)) {
      error = 'That name is already in use on this sheet.';
      return;
    }
    try {
      if (editingId === null) await addPerson(trimmed, grade);
      else await updatePerson(editingId, trimmed, grade);
      reset();
    } catch (e) {
      error = e instanceof HttpError && e.status === 409
        ? 'That name is already in use on this sheet.'
        : editingId === null ? 'Could not add the person.' : 'Could not save the person.';
    }
  }
</script>

<section data-testid="people">
  <h2>People</h2>

  <form data-testid="person-form" onsubmit={submit}>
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
    <button type="submit" data-testid="person-form-submit">{editingId === null ? 'Add person' : 'Save'}</button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={cancel}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>

  <table data-testid="people-list">
    <thead><tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th></th><th>Claims</th></tr></thead>
    <tbody>
      {#each people.list as person (person.id)}
        <tr data-testid="person-row-{person.id}">
          <td data-testid="person-name">{person.name}</td>
          <td data-testid="person-grade">{person.grade}</td>
          <td data-testid="person-claimed">{claimedBy(person.id)}</td>
          <td data-testid="person-due-total">{personDue(person)}</td>
          <td>
            <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
          </td>
          <td><PersonClaims personId={person.id} grade={person.grade} /></td>
        </tr>
      {/each}
    </tbody>
    <tfoot>
      <tr>
        <th colspan="2">Claimed total</th>
        <td data-testid="rollup-claimed-total">{claimedTotal()}</td>
        <td data-testid="rollup-due-total">{dueTotal(people.list)}</td>
        <td colspan="2"></td>
      </tr>
    </tfoot>
  </table>
</section>
