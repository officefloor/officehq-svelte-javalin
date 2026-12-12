<script lang="ts">
  import { session, signIn, loadSheet } from '../state/session.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    signinError = '';
    if (!name.trim()) {
      signinError = 'Type a name to sign in.';
      return;
    }
    try {
      await signIn(name.trim());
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
</script>

{#if !session.user}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>
      Name
      <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} />
    </label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>

  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>
      Sheet id
      <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} />
    </label>
    <button type="submit" data-testid="sheet-load">Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>

  {#if session.sheet}
    <p>Sheet: <strong data-testid="sheet-current-id">{session.sheet}</strong></p>
  {:else}
    <p data-testid="home-empty">No sheet loaded yet.</p>
  {/if}
{/if}
