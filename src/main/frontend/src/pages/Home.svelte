<script lang="ts">
  import { session, signIn, loadSheet } from '../session.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    signinError = '';
    if (name.trim() === '') {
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
    const id = sheetInput.trim();
    if (id === '') {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    loading = true;
    try {
      await loadSheet(id);
    } catch {
      sheetError = 'Could not load that sheet.';
    } finally {
      loading = false;
    }
  }
</script>

{#if session.user === null}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>
      Name
      <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} />
    </label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <header>
    Signed in as <strong data-testid="current-user">{session.user}</strong>
  </header>
  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>
      Sheet id
      <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} />
    </label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>
  {#if session.sheet !== null}
    <section data-testid="sheet">
      <h2>Sheet <span data-testid="sheet-current-id">{session.sheet}</span></h2>
      <p data-testid="home-empty">Nothing here yet.</p>
    </section>
  {:else}
    <p data-testid="sheet-none">Load a sheet to begin.</p>
  {/if}
{/if}
