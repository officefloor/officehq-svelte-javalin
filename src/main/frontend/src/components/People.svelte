<script lang="ts">
  import { HttpError } from '../api/http';
  import { people, addPerson, updatePerson, takeStatement, StaleEdit, GRADES, type Grade, type Person } from '../state/people.svelte';
  import { claimedBy, claimedTotal } from '../state/claims.svelte';
  import { personDue, dueTotal } from '../state/rates.svelte';
  import PersonClaims from './PersonClaims.svelte';
  import QuickAdd from './QuickAdd.svelte';

  let name = $state('');
  let grade = $state<Grade>('A');
  let editingId = $state<number | null>(null);
  // The version of the person the editor loaded, sent back with the save.
  let editingVersion = 0;
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;
  // A refused row action, shown on the person it belongs to.
  let rowError = $state<{ id: number; message: string } | null>(null);
  // People whose statement is waiting for its answer: another press meanwhile is ignored.
  const stating = new Set<number>();

  async function statement(person: Person): Promise<void> {
    if (stating.has(person.id)) return;
    rowError = null;
    stating.add(person.id);
    try {
      await takeStatement(person.id);
    } catch {
      rowError = { id: person.id, message: 'Could not take the statement.' };
    } finally {
      stating.delete(person.id);
    }
  }

  function reset(): void {
    name = '';
    grade = 'A';
    editingId = null;
  }

  function openEditor(person: Person): void {
    error = '';
    if (rowError?.id === person.id) rowError = null;
    editingId = person.id;
    editingVersion = person.version;
    name = person.name;
    grade = person.grade;
  }

  function cancel(): void {
    error = '';
    reset();
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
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
    busy = true;
    try {
      if (editingId === null) await addPerson(trimmed, grade);
      else await updatePerson(editingId, trimmed, grade, editingVersion);
      reset();
    } catch (e) {
      if (e instanceof StaleEdit) {
        // Show what is stored now; saving again saves over these values.
        editingVersion = e.current.version;
        name = e.current.name;
        grade = e.current.grade;
        error = 'Someone else saved this person meanwhile; the form now shows their values.';
        return;
      }
      error = e instanceof HttpError && e.status === 409
        ? 'That name is already in use on this sheet.'
        : editingId === null ? 'Could not add the person.' : 'Could not save the person.';
    } finally {
      busy = false;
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

  <QuickAdd />

  <table data-testid="people-list">
    <thead><tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th>Statements</th><th>Last stated</th><th>Stated on</th><th></th><th>Claims</th></tr></thead>
    <tbody>
      {#each people.list as person (person.id)}
        <tr data-testid="person-row-{person.id}">
          <td data-testid="person-name">{person.name}</td>
          <td data-testid="person-grade">{person.grade}</td>
          <td data-testid="person-claimed">{claimedBy(person.id)}</td>
          <td data-testid="person-due-total">{personDue(person)}</td>
          <td data-testid="person-statement-count">{person.statements}</td>
          <td data-testid="person-stated-total">{person.statedTotal ?? ''}</td>
          <td data-testid="person-statement-date">{person.statedOn ?? ''}</td>
          <td>
            <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
            <button type="button" data-testid="person-statement" onclick={() => statement(person)}>Statement</button>
            {#if rowError?.id === person.id}
              <p data-testid="person-error" role="alert">{rowError.message}</p>
            {/if}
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
        <td colspan="5"></td>
      </tr>
    </tfoot>
  </table>
</section>
