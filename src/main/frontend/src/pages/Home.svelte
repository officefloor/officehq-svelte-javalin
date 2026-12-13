<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson, postJson } from '../api/http';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);

  async function signIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    signinError = '';
    try {
      const res = await postJson<{ name: string }>('/api/signin', { name });
      session.user = res.name;
      session.sheet = null;
    } catch {
      signinError = 'Type a name to sign in.';
    }
  }

  async function loadSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    const id = sheetInput.trim();
    if (!id) {
      sheetError = 'Type a sheet id.';
      return;
    }
    loading = true;
    session.sheet = null;
    try {
      const res = await getJson<{ id: string }>(`/api/sheets/${encodeURIComponent(id)}`);
      session.sheet = res.id;
    } catch {
      sheetError = 'The sheet could not be loaded.';
    } finally {
      loading = false;
    }
  }
</script>

{#if !session.user}
  <form data-testid="signin-form" onsubmit={signIn}>
    <label>Name <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} /></label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>
  <form data-testid="sheet-form" onsubmit={loadSheet}>
    <label>Sheet <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} /></label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>
  {#if session.sheet}
    <section data-testid="sheet">
      <h2>Sheet <span data-testid="sheet-current-id">{session.sheet}</span></h2>
      <p data-testid="home-empty">Nothing here yet.</p>
    </section>
  {:else}
    <p data-testid="sheet-none">No sheet loaded.</p>
  {/if}
{/if}
