<script lang="ts">
  import { session } from '../state/session.svelte';
  import { loadSheetAsOf } from '../api/sheets';

  let date = $state('');
  let error = $state('');
  let busy = $state(false);

  /** Show the sheet as it stood at the end of a date ('' to show it as it stands now). */
  async function show(asOf: string): Promise<void> {
    if (busy) return;
    error = '';
    busy = true;
    const sheetId = session.sheet;
    try {
      const sheet = await loadSheetAsOf(sheetId, asOf);
      if (sheet.id === session.sheet) {
        session.asOf = asOf;
        session.today = sheet.today;
        session.archived = sheet.archived;
        session.lastSettleBatch = sheet.lastSettleBatch;
      }
    } catch {
      error = asOf ? `Could not show the sheet as of ${asOf}.` : 'Could not clear the as-of date.';
    } finally {
      busy = false;
    }
  }

  function submit(event: SubmitEvent): void {
    event.preventDefault();
    const wanted = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(wanted)) {
      error = 'Type a date (YYYY-MM-DD).';
      return;
    }
    void show(wanted);
  }
</script>

<form data-testid="asof-form" onsubmit={submit}>
  <p>As of: <span data-testid="sheet-asof">{session.asOf}</span></p>
  <label>
    Show as of
    <input type="date" data-testid="asof-date" bind:value={date} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="asof-set" disabled={busy}>Set</button>
  <button type="button" data-testid="asof-clear" disabled={busy} onclick={() => show('')}>Clear</button>
  {#if error}<p data-testid="asof-error" role="alert">{error}</p>{/if}
</form>
