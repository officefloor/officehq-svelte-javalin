<script lang="ts">
  import { session } from '../state/session.svelte';
  import { archiveSheet, cloneSheet, setSheetToday } from '../api/sheets';
  import { parentSheet } from '../state/parent.svelte';

  let date = $state('');
  let error = $state('');
  let saving = $state(false);
  let archiving = $state(false);
  let cloneTo = $state('');
  let clonedTo = $state('');
  let cloning = $state(false);

  async function clone(): Promise<void> {
    if (cloning) return;
    error = '';
    clonedTo = '';
    const target = cloneTo.trim();
    if (!target) {
      error = 'Type the id of the sheet to clone to.';
      return;
    }
    cloning = true;
    const sheetId = session.sheet;
    try {
      await cloneSheet(sheetId, target);
      if (sheetId === session.sheet) clonedTo = target;
    } catch {
      error = `Could not clone sheet ${sheetId} to ${target}.`;
    } finally {
      cloning = false;
    }
  }

  async function archive(): Promise<void> {
    if (archiving) return;
    error = '';
    archiving = true;
    const sheetId = session.sheet;
    try {
      const sheet = await archiveSheet(sheetId);
      if (sheet.id === session.sheet) session.archived = sheet.archived;
    } catch {
      error = `Could not archive sheet ${sheetId}.`;
    } finally {
      archiving = false;
    }
  }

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
      if (sheet.id === session.sheet) {
        session.today = sheet.today;
        session.archived = sheet.archived;
        session.lastSettleBatch = sheet.lastSettleBatch;
      }
    } catch {
      error = `Could not set today to ${wanted}.`;
    } finally {
      saving = false;
    }
  }
</script>

<p>Today: <span data-testid="sheet-today">{session.today}</span></p>
<p>
  Archived: <span data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</span>
  <button type="button" data-testid="sheet-archive" disabled={archiving} onclick={archive}>Archive sheet</button>
</p>
<p>
  <label>
    Clone to
    <input type="text" data-testid="sheet-clone-to" bind:value={cloneTo} oninput={() => (error = '')} />
  </label>
  <button type="button" data-testid="sheet-clone" disabled={cloning} onclick={clone}>Clone sheet</button>
  Last clone made: <span data-testid="sheet-cloned-to">{clonedTo}</span>
</p>
<p>Parent sheet: <span data-testid="sheet-parent">{parentSheet.id ?? ''}</span></p>
<form data-testid="sheet-today-form" onsubmit={submit}>
  <label>
    Set today
    <input type="date" data-testid="sheet-today-input" bind:value={date} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="sheet-today-save" disabled={saving}>Set</button>
  {#if error}<p data-testid="sheet-error" role="alert">{error}</p>{/if}
</form>
