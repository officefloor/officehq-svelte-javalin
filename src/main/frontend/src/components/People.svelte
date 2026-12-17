<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';

  // The people on the active sheet. `loaded` changes on every sheet load, so loading the same id
  // again re-reads the list from the store.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type Grade = 'A' | 'B' | 'C';
  type Person = { id: number; name: string; grade: Grade };
  const grades: Grade[] = ['A', 'B', 'C'];

  let people = $state<Person[]>([]);
  let listError = $state('');
  let editingId = $state<number | null>(null);
  let formName = $state('');
  let formGrade = $state<Grade>('A');
  let formError = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/people`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    people = [];
    listError = '';
    resetForm();
    getJson<Person[]>(path)
      .then((list) => {
        if (current) people = list;
      })
      .catch(() => {
        if (current) listError = 'The people could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  function resetForm(): void {
    editingId = null;
    formName = '';
    formGrade = 'A';
    formError = '';
  }

  function openEditor(person: Person): void {
    editingId = person.id;
    formName = person.name;
    formGrade = person.grade;
    formError = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    const name = formName.trim();
    if (!name) {
      formError = 'Type a name.';
      return;
    }
    const taken = people.some((p) => p.id !== editingId && p.name.toLowerCase() === name.toLowerCase());
    if (taken) {
      formError = 'That name is already in use on this sheet.';
      return;
    }
    const body = { name, grade: formGrade };
    const id = editingId;
    const path = base;
    saving = true;
    try {
      if (id === null) {
        const added = await postJson<Person>(path, body);
        if (path === base) people.push(added);
      } else {
        const saved = await postJson<Person>(`${path}/${id}`, body);
        if (path === base) people = people.map((p) => (p.id === saved.id ? saved : p));
      }
      if (path === base) resetForm();
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 409) formError = 'That name is already in use on this sheet.';
      else formError = id === null ? 'The person could not be added.' : 'The person could not be saved.';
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
      <input data-testid="person-form-name" bind:value={formName} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={formGrade} onchange={() => (formError = '')}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={resetForm}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error">{formError}</p>{/if}
  </form>

  {#if listError}<p data-testid="people-error">{listError}</p>{/if}

  <table data-testid="people-list">
    <thead>
      <tr><th>Name</th><th>Grade</th><th></th></tr>
    </thead>
    <tbody>
      {#each people as person (person.id)}
        <tr data-testid="person-row-{person.id}">
          <td data-testid="person-name" style="white-space: pre">{person.name}</td>
          <td data-testid="person-grade">{person.grade}</td>
          <td>
            <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
