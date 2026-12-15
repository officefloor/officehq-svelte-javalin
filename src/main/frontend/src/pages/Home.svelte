<script lang="ts">
  import { session } from '../session.svelte';
  import { postJson } from '../api/http';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);

  function signIn(event: SubmitEvent): void {
    event.preventDefault();
    const n = name.trim();
    if (n === '') {
      signinError = 'Type a name to sign in.';
      return;
    }
    signinError = '';
    session.user = n;
  }

  async function loadSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const id = sheetInput.trim();
    sheetError = '';
    if (id === '') {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    loading = true;
    try {
      const sheet = await postJson<{ id: string }>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
      session.sheet = sheet.id;
    } catch {
      sheetError = 'The sheet could not be loaded.';
    } finally {
      loading = false;
    }
  }
</script>

{#if session.user === ''}
  <form data-testid="signin-form" onsubmit={signIn}>
    <label>
      Name
      <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} />
    </label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>

  <form data-testid="sheet-form" onsubmit={loadSheet}>
    <label>
      Sheet id
      <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} />
    </label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}<p data-testid="sheet-load-error">{sheetError}</p>{/if}
  </form>

  {#if session.sheet !== ''}
    <p>Sheet <strong data-testid="sheet-current-id">{session.sheet}</strong></p>
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <p data-testid="home-empty">Load a sheet to begin.</p>
  {/if}
{/if}
