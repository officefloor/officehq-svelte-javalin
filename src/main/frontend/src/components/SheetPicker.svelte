<script lang="ts">
  import { session } from '../state/session.svelte';
  import { loadSheet } from '../api/sheets';

  let id = $state('');
  let error = $state('');
  let loading = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return; // a second submit before the first has answered does nothing more
    error = '';
    const wanted = id.trim();
    if (!wanted) {
      error = 'Type a sheet id to load.';
      return;
    }
    loading = true;
    try {
      const sheet = await loadSheet(wanted);
      session.sheet = sheet.id;
      session.today = sheet.today;
      session.archived = sheet.archived;
      session.lastSettleBatch = sheet.lastSettleBatch;
    } catch {
      error = `Could not load sheet ${wanted}.`;
    } finally {
      loading = false;
    }
  }
</script>

<form data-testid="sheet-form" onsubmit={submit}>
  <label>
    Sheet
    <input data-testid="sheet-id-input" bind:value={id} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
  {#if error}<p data-testid="sheet-load-error" role="alert">{error}</p>{/if}
</form>
<p>Active sheet: <span data-testid="sheet-current-id">{session.shownSheet === session.sheet ? session.sheet : ''}</span></p>
