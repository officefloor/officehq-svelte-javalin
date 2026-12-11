<script lang="ts">
  import { addNote, listNotes, type Note } from '../api/notes';

  // The sheet's notes, newest first, with the entry that adds one. The list is read when the sheet
  // is shown (under an as-of date, the notes added by then).
  let { sheetId }: { sheetId: string } = $props();

  let notes = $state<Note[]>([]);
  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    const id = sheetId;
    listNotes(id).then(
      (list) => {
        if (id === sheetId) notes = list;
      },
      () => {},
    );
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const note = text.trim();
    if (note === '') {
      error = 'Type a note to add.';
      return;
    }
    saving = true;
    try {
      notes.unshift(await addNote(sheetId, note));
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

  <form onsubmit={submit}>
    <label>
      Note
      <input data-testid="note-text" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="note-add" disabled={saving}>Add note</button>
    {#if error}
      <p role="alert" data-testid="note-error">{error}</p>
    {/if}
  </form>

  <ul data-testid="note-list">
    {#each notes as n (n.id)}
      <li data-testid="note-line">{n.addedOn} {n.addedBy}: {n.text}</li>
    {/each}
  </ul>
</section>
