<script lang="ts">
  import { notes, addNote } from '../notes.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (text.trim() === '') {
      error = 'Type the note.';
      return;
    }
    saving = true;
    try {
      await addNote(sheet, text);
      text = '';
    } catch {
      error = 'Could not add that note.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="notes">
  <h3>Notes</h3>
  <ul data-testid="notes-list">
    {#each notes.list as n (n.id)}
      <li data-testid="note-line">{n.date} {n.user}: {n.text}</li>
    {/each}
  </ul>
  <form data-testid="note-form" onsubmit={submit}>
    <label>
      Note
      <input data-testid="note-text" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="note-add" disabled={saving}>Add note</button>
    {#if error}<p data-testid="note-error" role="alert">{error}</p>{/if}
  </form>
</section>
