<script lang="ts">
  import { session } from '../state/session.svelte';
  import { addNote, getNotes, type Note } from '../api/notes';

  const sheet = session.sheet;

  let notes = $state<Note[]>([]);
  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    getNotes(sheet).then((n) => (notes = n)).catch(() => (error = 'Could not load the notes.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const wanted = text.trim();
    if (!wanted) {
      error = 'Type a note.';
      return;
    }
    saving = true;
    try {
      notes = await addNote(sheet, wanted);
      text = '';
    } catch {
      error = 'Could not add the note.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="notes">
  <h3>Notes</h3>
  <form data-testid="note-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Note
      <input data-testid="note-text" bind:value={text} />
    </label>
    <button type="submit" data-testid="note-add" disabled={saving}>Add note</button>
    {#if error}<p data-testid="note-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="note-list">
    {#each notes as n (n.id)}
      <li data-testid="note-line">{n.date} {n.user}: {n.text}</li>
    {/each}
  </ul>
</section>
