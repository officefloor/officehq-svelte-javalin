<script lang="ts">
  import { session } from '../session.svelte';
  import { claimedCents, money, people, personDueCents, type Grade, type Person } from '../people.svelte';
  import PersonRow from './PersonRow.svelte';
  import { HttpError, postJson } from '../api/http';

  const grades: Grade[] = ['A', 'B', 'C'];

  let name = $state('');
  let grade = $state<Grade>('A');
  let editingId = $state<number | null>(null);
  let formError = $state('');
  let saving = $state(false);

  const claimedTotal = $derived(money(people.list.reduce((sum, p) => sum + claimedCents(p), 0)));
  // A person whose grade has no rate (n/a) is skipped.
  const dueTotal = $derived(money(people.list.reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0)));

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
        if (i >= 0) {
          people.list[i].name = saved.name;
          people.list[i].grade = saved.grade;
        }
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
  <p>Claimed total <strong data-testid="rollup-claimed-total">{claimedTotal}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{dueTotal}</strong></p>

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
      <thead><tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th></th><th></th><th></th></tr></thead>
      {#each people.list as p (p.id)}
        <PersonRow person={p} onEdit={openEditor} />
      {/each}
    </table>
  {/if}
</section>
