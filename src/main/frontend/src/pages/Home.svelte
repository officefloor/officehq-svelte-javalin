<script lang="ts">
  import { session } from '../session.svelte';
  import { loadSheet, setSheetToday } from '../api/sheets';
  import People from '../components/People.svelte';
  import Settings from '../components/Settings.svelte';

  let signinName = $state('');
  let signinError = $state('');

  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  // Bumped on every sheet load, so the sheet's contents are re-read even when the same id loads.
  let loads = $state(0);

  // Whether retired people are listed: off when the screen is first opened, and left as it is by
  // loading a sheet.
  let showRetired = $state(false);

  let todayInput = $state('');
  let todayError = $state('');
  let savingToday = $state(false);

  function signIn(event: SubmitEvent): void {
    event.preventDefault();
    const name = signinName.trim();
    if (name === '') {
      signinError = 'Type a name to sign in.';
      return;
    }
    signinError = '';
    session.user = name;
    session.sheetId = '';
    session.today = '';
  }

  function signOut(): void {
    session.user = '';
    session.sheetId = '';
    session.today = '';
    signinName = '';
  }

  async function load(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const id = sheetInput.trim();
    sheetError = '';
    if (id === '') {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    loading = true;
    try {
      const sheet = await loadSheet(id);
      session.sheetId = sheet.id;
      session.today = sheet.today;
      session.floor = sheet.floor;
      session.terms = sheet.terms;
      session.latePct = sheet.latePct;
      session.policyDate = sheet.policyDate;
      session.cap = sheet.cap;
      loads += 1;
      todayInput = sheet.today;
      todayError = '';
    } catch {
      sheetError = `Could not load sheet ${id}.`;
    } finally {
      loading = false;
    }
  }

  async function saveToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingToday) return; // a second submit before the first has answered
    const date = todayInput.trim();
    todayError = '';
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      todayError = 'Type a date as YYYY-MM-DD.';
      return;
    }
    const sheetId = session.sheetId;
    savingToday = true;
    try {
      const sheet = await setSheetToday(sheetId, date);
      if (session.sheetId === sheet.id) session.today = sheet.today;
    } catch {
      todayError = `Could not set today to ${date}.`;
    } finally {
      savingToday = false;
    }
  }
</script>

{#if session.user === ''}
  <form data-testid="signin-form" onsubmit={signIn}>
    <label>
      Name
      <input data-testid="signin-name" bind:value={signinName} oninput={() => (signinError = '')} />
    </label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}
      <p role="alert" data-testid="signin-error">{signinError}</p>
    {/if}
  </form>
{:else}
  <header>
    <span>Signed in as <strong data-testid="current-user">{session.user}</strong></span>
    <button type="button" data-testid="signout" onclick={signOut}>Sign out</button>
  </header>

  <form data-testid="sheet-form" onsubmit={load}>
    <label>
      Sheet id
      <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} />
    </label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}
      <p role="alert" data-testid="sheet-load-error">{sheetError}</p>
    {/if}
  </form>

  {#if session.sheetId === ''}
    <p data-testid="sheet-none">Load a sheet to begin.</p>
  {:else}
    <section data-testid="sheet">
      <h2>Sheet <span data-testid="sheet-current-id">{session.sheetId}</span></h2>
      <form data-testid="sheet-today-form" onsubmit={saveToday}>
        <span>Today <strong data-testid="sheet-today">{session.today}</strong></span>
        <label>
          Change to
          <input
            type="date"
            data-testid="sheet-today-input"
            bind:value={todayInput}
            oninput={() => (todayError = '')}
          />
        </label>
        <button type="submit" data-testid="sheet-today-save" disabled={savingToday}>Set today</button>
        {#if todayError}
          <p role="alert" data-testid="sheet-error">{todayError}</p>
        {/if}
      </form>
      <label>
        <input type="checkbox" data-testid="show-retired" bind:checked={showRetired} />
        Show retired
      </label>
      {#key loads}
        <People sheetId={session.sheetId} {showRetired} />
        <Settings sheetId={session.sheetId} />
      {/key}
    </section>
  {/if}
{/if}
