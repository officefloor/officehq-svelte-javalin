<script lang="ts">
  import { session, signIn, loadSheet } from '../session.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);

  function submitSignIn(event: SubmitEvent): void {
    event.preventDefault();
    signinError = '';
    try {
      signIn(name);
    } catch (e) {
      signinError = (e as Error).message;
    }
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    loading = true;
    try {
      await loadSheet(sheetInput);
    } catch (e) {
      sheetError = (e as Error).message;
    } finally {
      loading = false;
    }
  }
</script>

{#if session.user === null}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>Name <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} /></label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p role="alert" data-testid="signin-error">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>

  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>Sheet <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} /></label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}<p role="alert" data-testid="sheet-error">{sheetError}</p>{/if}
  </form>

  {#if session.sheet === null}
    <p data-testid="home-empty">No sheet loaded.</p>
  {:else}
    <p>Sheet <strong data-testid="sheet-current-id">{session.sheet}</strong></p>
  {/if}
{/if}
