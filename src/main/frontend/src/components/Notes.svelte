<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';

  // The sheet's notes, newest first, each shown with the sheet's today when it was added and who
  // added it. `loaded` changes on every sheet load (and as-of change), so the list is re-read then.
  type Note = { id: number; addedOn: string; by: string; text: string };

  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  let notes = $state<Note[]>([]);
  let textInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    notes = [];
    error = '';
    getJson<Note[]>(`${path}/notes`)
      .then((list) => {
        if (current) notes = list;
      })
      .catch(() => {
        if (current) error = 'The notes could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const text = textInput.trim();
    if (!text) {
      error = 'Type the note.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<Note>(`${path}/notes`, { text });
      if (path === base) {
        notes = [saved, ...notes];
        textInput = '';
      }
    } catch (e) {
      if (path === base) {
        error =
          e instanceof HttpError && e.status === 400
            ? 'Type the note (at most 2000 characters).'
            : e instanceof HttpError && (e.status === 403 || e.status === 409)
            ? 'The note cannot be added: the sheet cannot be changed.'
            : 'The note could not be added.';
      }
    } finally {
      saving = false;
    }
  }

  const clear = () => (error = '');
</script>

<section data-testid="notes">
  <h3>Notes</h3>
  <form data-testid="note-form" onsubmit={submit}>
    <label>
      Note
      <input data-testid="note-text" bind:value={textInput} oninput={clear} />
    </label>
    <button type="submit" data-testid="note-add" disabled={saving}>Add note</button>
    {#if error}<p data-testid="note-error">{error}</p>{/if}
  </form>
  <ul data-testid="note-list">
    {#each notes as n (n.id)}
      <li data-testid="note-line">{n.addedOn} {n.by}: {n.text}</li>
    {/each}
  </ul>
</section>
