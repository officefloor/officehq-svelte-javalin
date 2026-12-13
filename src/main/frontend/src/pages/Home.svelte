<script lang="ts">
  import { session } from '../session.svelte';
  import { getJson, postJson, HttpError } from '../api/http';
  import People from '../components/People.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  let todayInput = $state('');
  let savingToday = $state(false);

  type SheetView = { id: string; today: string; archived: boolean };
  let archived = $state(false);
  let archiving = $state(false);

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
    session.today = null;
    try {
      const res = await getJson<SheetView>(`/api/sheets/${encodeURIComponent(id)}`);
      session.sheet = res.id;
      session.today = res.today;
      todayInput = res.today;
      archived = res.archived;
    } catch {
      sheetError = 'The sheet could not be loaded.';
    } finally {
      loading = false;
    }
  }

  async function saveToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingToday) return;
    sheetError = '';
    if (!session.sheet) return;
    savingToday = true;
    try {
      const res = await postJson<SheetView>(`/api/sheets/${encodeURIComponent(session.sheet)}/today`, {
        today: todayInput.trim(),
      });
      session.today = res.today;
      todayInput = res.today;
    } catch (e) {
      sheetError =
        e instanceof HttpError && e.status === 423 ? 'The sheet is archived.' : 'Type a date as YYYY-MM-DD.';
    } finally {
      savingToday = false;
    }
  }

  async function archiveSheet(): Promise<void> {
    if (archiving || !session.sheet) return;
    sheetError = '';
    archiving = true;
    try {
      const res = await postJson<SheetView>(`/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {});
      archived = res.archived;
    } catch (e) {
      sheetError =
        e instanceof HttpError && e.status === 423
          ? 'The sheet is already archived.'
          : 'Only a steward can archive the sheet.';
    } finally {
      archiving = false;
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
      <p>Today <strong data-testid="sheet-today">{session.today}</strong></p>
      <p>
        Archived <strong data-testid="sheet-archived">{archived ? 'yes' : 'no'}</strong>
        <button type="button" data-testid="sheet-archive" disabled={archiving} onclick={archiveSheet}>Archive sheet</button>
      </p>
      <form data-testid="sheet-today-form" onsubmit={saveToday}>
        <label>
          Change today
          <input
            data-testid="sheet-today-input"
            placeholder="YYYY-MM-DD"
            bind:value={todayInput}
            oninput={() => (sheetError = '')}
          />
        </label>
        <button type="submit" data-testid="sheet-today-save" disabled={savingToday}>Set today</button>
      </form>
      <People sheet={session.sheet} />
    </section>
  {:else}
    <p data-testid="sheet-none">No sheet loaded.</p>
  {/if}
{/if}
