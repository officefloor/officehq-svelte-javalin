<script lang="ts">
  import { session, signIn, loadSheet, setToday } from '../session.svelte';
  import People from '../components/People.svelte';

  let name = $state('');
  let sheetInput = $state('');
  let signinError = $state('');
  let sheetError = $state('');
  let todayInput = $state('');

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    signinError = '';
    if (!name.trim()) {
      signinError = 'Type a name to sign in.';
      return;
    }
    try {
      await signIn(name);
    } catch {
      signinError = 'Could not sign in.';
    }
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    if (!sheetInput.trim()) {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    try {
      await loadSheet(sheetInput.trim());
    } catch {
      sheetError = 'Could not load that sheet.';
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    const date = todayInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      sheetError = 'Type today as yyyy-mm-dd.';
      return;
    }
    try {
      await setToday(date);
    } catch {
      sheetError = 'Could not change the sheet\'s today.';
    }
  }
</script>

{#if !session.user}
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
  {#if session.sheet}
    <p>Sheet: <strong data-testid="sheet-current-id">{session.sheet}</strong></p>
    <p>Today: <strong data-testid="sheet-today">{session.today}</strong></p>
    <form data-testid="sheet-today-form" onsubmit={submitToday}>
      <label>Change today <input data-testid="sheet-today-input" placeholder="yyyy-mm-dd" bind:value={todayInput} oninput={() => (sheetError = '')} /></label>
      <button type="submit" data-testid="sheet-today-save">Set today</button>
    </form>
    <People />
  {:else}
    <p data-testid="home-empty">No sheet loaded.</p>
  {/if}
{/if}
