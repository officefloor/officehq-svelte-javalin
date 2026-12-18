<script lang="ts">
  import { session } from '../state/session.svelte';
  import { setSheetToday } from '../api/sheets';

  let date = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing more
    error = '';
    const wanted = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(wanted)) {
      error = 'Type a date (YYYY-MM-DD).';
      return;
    }
    saving = true;
    try {
      const sheet = await setSheetToday(session.sheet, wanted);
      if (sheet.id === session.sheet) session.today = sheet.today;
    } catch {
      error = `Could not set today to ${wanted}.`;
    } finally {
      saving = false;
    }
  }
</script>

<p>Today: <span data-testid="sheet-today">{session.today}</span></p>
<form data-testid="sheet-today-form" onsubmit={submit}>
  <label>
    Set today
    <input type="date" data-testid="sheet-today-input" bind:value={date} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="sheet-today-save" disabled={saving}>Set</button>
  {#if error}<p data-testid="sheet-error" role="alert">{error}</p>{/if}
</form>
