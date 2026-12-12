<script lang="ts">
  import { notes, addNote } from '../state/notes.svelte';

  let text = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const note = text.trim();
    if (!note) {
      error = 'Type the note.';
      return;
    }
    busy = true;
    try {
      await addNote(note);
      text = '';
    } catch {
      error = 'Could not add the note.';
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="notes">
  <h2>Notes</h2>

  <form data-testid="note-form" onsubmit={submit}>
    <label>
      Note
      <input type="text" data-testid="note-text" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="note-add">Add note</button>
    {#if error}<p data-testid="note-error" role="alert">{error}</p>{/if}
  </form>

  <ul data-testid="note-list">
    {#each notes.list as n (n.id)}
      <li data-testid="note-line">{n.date} {n.user}: {n.text}</li>
    {/each}
  </ul>
</section>
