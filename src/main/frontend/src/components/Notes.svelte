<script lang="ts">
  import { notes, addNote } from '../notes.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addNote(sheet, text);
      text = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="notes">
  <h3>Notes</h3>
  <form data-testid="note-form" onsubmit={submit}>
    <label>Note <input data-testid="note-text" bind:value={text} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="note-add" disabled={saving}>Add note</button>
    {#if error}<p role="alert" data-testid="note-error">{error}</p>{/if}
  </form>
  <ul data-testid="note-list">
    {#each notes.list as note (note.id)}
      <li data-testid="note-line">{note.day} {note.by}: {note.text}</li>
    {/each}
  </ul>
</section>
