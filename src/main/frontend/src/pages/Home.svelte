<script lang="ts">
  import { session, signIn } from '../session.svelte';
  import { postJson } from '../api/http';

  let nameInput = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(0);

  function submitSignIn(event: SubmitEvent): void {
    event.preventDefault();
    signinError = '';
    if (!nameInput.trim()) {
      signinError = 'Type a name to sign in.';
      return;
    }
    signIn(nameInput);
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    const id = sheetInput.trim();
    if (!id) {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    const ticket = ++loading;
    try {
      const sheet = await postJson<{ id: string }>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
      if (ticket === loading) session.sheetId = sheet.id;
    } catch {
      if (ticket === loading) sheetError = 'The sheet could not be loaded.';
    }
  }
</script>

{#if !session.user}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>
      Name
      <input data-testid="signin-name" bind:value={nameInput} oninput={() => (signinError = '')} />
    </label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>

  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>
      Sheet id
      <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} />
    </label>
    <button type="submit" data-testid="sheet-load">Load</button>
    {#if sheetError}<p data-testid="sheet-error">{sheetError}</p>{/if}
  </form>

  {#if session.sheetId}
    <p>Sheet: <strong data-testid="sheet-current-id">{session.sheetId}</strong></p>
  {:else}
    <p data-testid="home-empty">Load a sheet to begin.</p>
  {/if}
{/if}
