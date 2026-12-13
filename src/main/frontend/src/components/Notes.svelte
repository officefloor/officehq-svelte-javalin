<script lang="ts">
  import { session } from '../session.svelte';
  import { notes, addNote, loadNotes } from '../notes.svelte';

  let text = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // Every load of a sheet (including re-loading the same one) re-reads its notes.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    text = '';
    formError = '';
    loadNotes(sheet).catch(() => (formError = 'Could not read the notes on this sheet.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const value = text.trim();
    if (!value) {
      formError = 'Write a note to add.';
      return;
    }
    submitting = true;
    try {
      await addNote(value);
      text = '';
    } catch {
      formError = 'Could not add the note.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="notes">
  <h2>Notes</h2>
  <form data-testid="note-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Note <input data-testid="note-text" bind:value={text} /></label>
    <button type="submit" data-testid="note-add">Add note</button>
    {#if formError}<p data-testid="note-error" role="alert">{formError}</p>{/if}
  </form>
  <ul data-testid="notes-list">
    {#each notes.list as n (n.id)}
      <li data-testid="note-line">{n.date} {n.user}: {n.text}</li>
    {/each}
  </ul>
</section>
