<script lang="ts">
  import { session } from '../session.svelte';
  import { people, type Grade, type Person } from '../people.svelte';
  import { HttpError, postJson } from '../api/http';

  const grades: Grade[] = ['A', 'B', 'C'];

  let name = $state('');
  let grade = $state<Grade>('A');
  let editingId = $state<number | null>(null);
  let formError = $state('');
  let saving = $state(false);

  function reset(): void {
    name = '';
    grade = 'A';
    editingId = null;
  }

  function openEditor(p: Person): void {
    formError = '';
    editingId = p.id;
    name = p.name;
    grade = p.grade;
  }

  function cancel(): void {
    formError = '';
    reset();
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    if (name.trim() === '') {
      formError = 'Type a name.';
      return;
    }
    const base = `/api/sheets/${encodeURIComponent(session.sheet)}/people`;
    const id = editingId;
    saving = true;
    try {
      if (id === null) {
        const added = await postJson<Person>(base, { name, grade });
        people.list.push(added);
      } else {
        const saved = await postJson<Person>(`${base}/${id}`, { name, grade });
        const i = people.list.findIndex((p) => p.id === id);
        if (i >= 0) people.list[i] = saved;
      }
      reset();
    } catch (e) {
      formError = e instanceof HttpError && e.status === 409
        ? 'That name is already in use.'
        : id === null ? 'The person could not be added.' : 'The person could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="people">
  <h2>People</h2>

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
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={cancel}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error">{formError}</p>{/if}
  </form>

  {#if people.list.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead><tr><th>Name</th><th>Grade</th><th></th></tr></thead>
      <tbody>
        {#each people.list as p (p.id)}
          <tr data-testid="person-row-{p.id}">
            <td data-testid="person-name">{p.name}</td>
            <td data-testid="person-grade">{p.grade}</td>
            <td><button type="button" data-testid="person-edit-{p.id}" onclick={() => openEditor(p)}>Edit</button></td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
