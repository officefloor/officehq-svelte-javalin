<script lang="ts">
  import { session } from '../session.svelte';
  import { loadSheet } from '../api/sheets';

  let signinName = $state('');
  let signinError = $state('');

  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);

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
  }

  function signOut(): void {
    session.user = '';
    session.sheetId = '';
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
    } catch {
      sheetError = `Could not load sheet ${id}.`;
    } finally {
      loading = false;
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
      <p data-testid="home-empty">Nothing here yet.</p>
    </section>
  {/if}
{/if}
