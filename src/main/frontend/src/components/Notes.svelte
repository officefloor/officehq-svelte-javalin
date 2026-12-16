<script lang="ts">
  import { session } from '../session.svelte';
  import { people, type Note } from '../people.svelte';
  import { postJson } from '../api/http';

  let text = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const t = text.trim();
    if (t === '') {
      formError = 'Type the note to add.';
      return;
    }
    saving = true;
    try {
      people.notes = await postJson<Note[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/notes`, { text: t });
      text = '';
    } catch {
      formError = 'The note could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="notes">
  <h2>Notes</h2>
  <ul data-testid="notes-list">
    {#each people.notes as n (n.id)}
      <li data-testid="note-line">{n.date} {n.user}: {n.text}</li>
    {/each}
  </ul>
  <form data-testid="note-form" onsubmit={submit}>
    <label>
      Note
      <input data-testid="note-text" bind:value={text} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="note-add" disabled={saving}>Add note</button>
    {#if formError}<p data-testid="note-error">{formError}</p>{/if}
  </form>
</section>
