<script lang="ts">
  import { session, signIn, loadSheet, setToday, archiveSheet } from '../session.svelte';
  import { loadPeople } from '../people.svelte';
  import { loadClaims } from '../claims.svelte';
  import { loadRates } from '../rates.svelte';
  import { loadPeriods } from '../periods.svelte';
  import { loadSettings } from '../settings.svelte';
  import People from '../components/People.svelte';
  import Rates from '../components/Rates.svelte';
  import Periods from '../components/Periods.svelte';
  import Settings from '../components/Settings.svelte';
  import Summary from '../components/Summary.svelte';
  import Header from '../components/Header.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let todayInput = $state('');
  // A form whose submit is waiting for its answer drops a second submit.
  const busy = { today: false, signin: false, sheet: false, archive: false };

  async function once(key: keyof typeof busy, run: () => Promise<void>): Promise<void> {
    if (busy[key]) return;
    busy[key] = true;
    try {
      await run();
    } finally {
      busy[key] = false;
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('today', async () => {
      sheetError = '';
      if (!/^\d{4}-\d{2}-\d{2}$/.test(todayInput.trim())) {
        sheetError = 'Type a date as YYYY-MM-DD.';
        return;
      }
      try {
        await setToday(todayInput.trim());
        // The dated settings shown are those in force on the sheet's today, so they follow it.
        // A new today may close periods past their grace days, so the periods are re-read too.
        if (session.sheet) await Promise.all([loadSettings(session.sheet), loadPeriods(session.sheet)]);
      } catch {
        sheetError = 'The date could not be set.';
      }
    });
  }

  async function archive(): Promise<void> {
    return once('archive', async () => {
      sheetError = '';
      try {
        await archiveSheet();
      } catch {
        sheetError = 'The sheet could not be archived.';
      }
    });
  }

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('signin', async () => {
      signinError = '';
      if (name.trim() === '') {
        signinError = 'Type a name to sign in.';
        return;
      }
      try {
        await signIn(name.trim());
      } catch {
        signinError = 'Sign-in failed.';
      }
    });
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy.sheet) return;
    sheetError = '';
    if (sheetInput.trim() === '') {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    try {
      // Only the load itself (which may create the sheet) holds the form; re-reading its contents
      // does not, so the next load can follow as soon as this one has answered.
      await once('sheet', () => loadSheet(sheetInput.trim()));
      const sheet = session.sheet!;
      await Promise.all([loadPeople(sheet), loadClaims(sheet), loadRates(sheet), loadPeriods(sheet), loadSettings(sheet)]);
    } catch {
      sheetError = 'The sheet could not be loaded.';
    }
  }
</script>

<Header />
{#if session.user === null}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>Name <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} /></label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>
  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>Sheet id <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} /></label>
    <button type="submit" data-testid="sheet-load">Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>
  {#if session.sheet === null}
    <p data-testid="home-empty">Load a sheet to begin.</p>
  {:else}
    <p>Sheet <strong data-testid="sheet-current-id">{session.sheet}</strong></p>
    <p>Today <strong data-testid="sheet-today">{session.today}</strong></p>
    <form data-testid="sheet-today-form" onsubmit={submitToday}>
      <label>
        Change today
        <input type="date" data-testid="sheet-today-input" bind:value={todayInput} oninput={() => (sheetError = '')} />
      </label>
      <button type="submit" data-testid="sheet-today-save">Set today</button>
    </form>
    <p>
      Archived <strong data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</strong>
      <button type="button" data-testid="sheet-archive" onclick={archive}>Archive sheet</button>
    </p>
    {#key session.sheet}<Settings /><Rates /><Periods /><People /><Summary />{/key}
  {/if}
{/if}
