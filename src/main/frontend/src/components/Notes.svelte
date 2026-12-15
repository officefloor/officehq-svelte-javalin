<script lang="ts">
  import { notes, addNote } from '../notes.svelte';

  let text = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    const t = text.trim();
    if (t === '') {
      error = 'Type a note to add.';
      return;
    }
    submitting = true;
    try {
      await addNote(t);
      text = '';
    } catch {
      error = 'The note could not be added.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="notes">
  <h2>Notes</h2>
  <form data-testid="note-form" onsubmit={submit}>
    <label>Note <input type="text" data-testid="note-text" bind:value={text} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="note-add">Add note</button>
    {#if error}<p data-testid="note-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="notes-list">
    {#each notes.list as n (n.id)}
      <li data-testid="note-line">{n.addedOn} {n.user}: {n.text}</li>
    {/each}
  </ul>
</section>
