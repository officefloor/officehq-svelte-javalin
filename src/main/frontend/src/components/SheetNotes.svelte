<script lang="ts">
  import { getJson, postJson } from '../api/http';

  let { sheet }: { sheet: string } = $props();

  type Note = { addedOn: string; user: string; text: string };

  /** The sheet's notes, newest first. */
  let notes = $state<Note[]>([]);
  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/notes`);

  $effect(() => {
    const at = url;
    getJson<Note[]>(at)
      .then((loaded) => {
        if (at === url) notes = loaded;
      })
      .catch(() => (error = 'The notes could not be loaded.'));
  });

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (!text.trim()) {
      error = 'Type a note to add.';
      return;
    }
    saving = true;
    try {
      notes = await postJson<Note[]>(url, { text });
      text = '';
    } catch {
      error = 'The note could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="notes">
  <h4>Notes</h4>
  <form data-testid="note-form" onsubmit={add} oninput={() => (error = '')}>
    <label>Note <input data-testid="note-text" bind:value={text} /></label>
    <button type="submit" data-testid="note-add" disabled={saving}>Add note</button>
    {#if error}<p data-testid="note-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="note-list">
    {#each notes as n, i (i)}
      <li data-testid="note-line">{n.addedOn} {n.user}: {n.text}</li>
    {/each}
  </ul>
</section>
