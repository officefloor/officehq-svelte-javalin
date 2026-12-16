<script lang="ts">
  import { session } from '../session.svelte';
  import { postJson } from '../api/http';
  import { people, selection, type Period, type Person, type Rate, type Settings } from '../people.svelte';
  import People from '../components/People.svelte';
  import Rates from '../components/Rates.svelte';
  import Periods from '../components/Periods.svelte';
  import SheetSettings from '../components/SheetSettings.svelte';
  import Summary from '../components/Summary.svelte';
  import Header from '../components/Header.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  let todayInput = $state('');
  let sheetActionError = $state('');
  let savingToday = $state(false);
  let archiving = $state(false);

  type Sheet = { id: string; today: string; people: Person[]; rates: Rate[]; periods: Period[]; settings: Settings; watched: number[]; editing: number[]; archived: boolean };

  function show(sheet: Sheet): void {
    session.sheet = sheet.id;
    session.today = sheet.today;
    session.archived = sheet.archived;
    todayInput = sheet.today;
    people.list = sheet.people;
    people.rates = sheet.rates;
    people.periods = sheet.periods;
    people.settings = sheet.settings;
    people.watched = sheet.watched;
    people.editing = sheet.editing ?? [];
    selection.claims = [];
  }

  async function saveToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingToday) return; // a second submit before the first has answered
    sheetActionError = '';
    const date = todayInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      sheetActionError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    savingToday = true;
    try {
      show(await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/today`, { today: date }));
    } catch {
      sheetActionError = 'The date could not be set.';
    } finally {
      savingToday = false;
    }
  }

  async function archiveSheet(): Promise<void> {
    if (archiving) return; // a second press before the first has answered
    sheetActionError = '';
    archiving = true;
    try {
      show(await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/archive`, {}));
    } catch {
      sheetActionError = session.archived
        ? 'The sheet is already archived.'
        : 'The sheet could not be archived: only a steward can archive it, and nothing on an archived sheet may change.';
    } finally {
      archiving = false;
    }
  }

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
    if (loading) return; // a second submit before the first has answered
    const id = sheetInput.trim();
    sheetError = '';
    if (id === '') {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    loading = true;
    try {
      sheetActionError = '';
      show(await postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {}));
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
    <form data-testid="sheet-today-form" onsubmit={saveToday}>
      <p>Today <strong data-testid="sheet-today">{session.today}</strong></p>
      <label>
        Change today
        <input
          data-testid="sheet-today-input"
          placeholder="yyyy-mm-dd"
          bind:value={todayInput}
          oninput={() => (sheetActionError = '')}
        />
      </label>
      <button type="submit" data-testid="sheet-today-save" disabled={savingToday}>Set today</button>
    </form>
    <p>
      Archived <strong data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</strong>
      <button type="button" data-testid="sheet-archive" disabled={archiving} onclick={archiveSheet}>Archive sheet</button>
    </p>
    {#if sheetActionError}<p data-testid="sheet-error">{sheetActionError}</p>{/if}
    {#key session.sheet}<Header /><Rates /><SheetSettings /><Periods /><People /><Summary />{/key}
  {:else}
    <p data-testid="home-empty">Load a sheet to begin.</p>
  {/if}
{/if}
