<script lang="ts">
  import { people, addPerson, updatePerson, GRADES, type Grade, type Person } from '../state/people.svelte';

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
    if (!name.trim()) {
      error = 'Type a name for the person.';
      return;
    }
    try {
      if (editingId === null) await addPerson(name, grade);
      else await updatePerson(editingId, name, grade);
      reset();
    } catch {
      error = editingId === null ? 'Could not add the person.' : 'Could not save the person.';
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
    <thead><tr><th>Name</th><th>Grade</th><th></th></tr></thead>
    <tbody>
      {#each people.list as person (person.id)}
        <tr data-testid="person-row-{person.id}">
          <td data-testid="person-name">{person.name}</td>
          <td data-testid="person-grade">{person.grade}</td>
          <td>
            <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
