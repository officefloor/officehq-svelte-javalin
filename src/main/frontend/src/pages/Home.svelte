<script lang="ts">
  import { session } from '../session.svelte';
  import { postJson } from '../api/http';
  import { LOCALES, loadLocale, locale, saveLocale, type Locale } from '../locale.svelte';
  import { people, selection, type Period, type Person, type Rate, type Settings, type Pool, type Crew, type Plan, type Template, type VoidReason, type Note, type Descendants, type Share, type Grade } from '../people.svelte';
  import { loadColumns } from '../columns.svelte';
  import People from '../components/People.svelte';
  import Rates from '../components/Rates.svelte';
  import Holidays from '../components/Holidays.svelte';
  import VoidReasons from '../components/VoidReasons.svelte';
  import Notes from '../components/Notes.svelte';
  import Templates from '../components/Templates.svelte';
  import Pools from '../components/Pools.svelte';
  import Crews from '../components/Crews.svelte';
  import Periods from '../components/Periods.svelte';
  import SheetSettings from '../components/SheetSettings.svelte';
  import Summary from '../components/Summary.svelte';
  import Dashboard from '../components/Dashboard.svelte';
  import Header from '../components/Header.svelte';
  import Consolidated from '../components/Consolidated.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import Duplicates from '../components/Duplicates.svelte';
  import SnapshotCompare from '../components/SnapshotCompare.svelte';
  import SheetCompare from '../components/SheetCompare.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  let todayInput = $state('');
  let sheetActionError = $state('');
  let savingToday = $state(false);
  let archiving = $state(false);
  let cloneTo = $state('');
  let clonedTo = $state('');
  let cloning = $state(false);
  let asOfInput = $state('');
  let asOfError = $state('');
  let settingAsOf = $state(false);
  let previewInput = $state('');
  let previewError = $state('');
  let settingPreview = $state(false);
  let localeInput = $state<Locale>('en');
  let localeError = $state('');
  let savingLocale = $state(false);

  /** Re-reads the signed-in user's saved locale; the select follows it. */
  async function refreshLocale(): Promise<void> {
    try {
      await loadLocale();
      localeInput = locale.current;
    } catch {
      // keep the locale already shown
    }
  }

  async function chooseLocale(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingLocale) return; // a second submit before the first has answered
    localeError = '';
    savingLocale = true;
    try {
      await saveLocale(localeInput);
    } catch {
      localeError = 'The locale could not be saved.';
    } finally {
      savingLocale = false;
    }
  }

  type Sheet = { id: string; today: string; people: Person[]; rates: Rate[]; holidays: string[]; tags: string[]; voidReasons: VoidReason[]; notes?: Note[]; templates: Template[]; plans: Plan[]; pools: Pool[]; crews: Crew[]; comments: Record<number, string[]>; lines?: Record<number, string[]>; shares?: Record<number, Share[]>; grades?: Grade[]; retiredGrades?: Grade[]; periods: Period[]; settings: Settings; watched: number[]; role?: string; editing: number[]; archived: boolean; preview?: string | null; lastBatch: number | null; descendants?: Descendants };

  function show(sheet: Sheet): void {
    session.sheet = sheet.id;
    session.realToday = sheet.today;
    // While a preview is set, every figure is shown as if the sheet's today were that date.
    session.today = sheet.preview || sheet.today;
    session.archived = sheet.archived;
    todayInput = sheet.today;
    people.list = sheet.people;
    people.addedHere = [];
    people.rates = sheet.rates;
    people.holidays = sheet.holidays ?? [];
    people.tags = sheet.tags ?? [];
    people.voidReasons = sheet.voidReasons ?? [];
    people.notes = sheet.notes ?? [];
    people.templates = sheet.templates ?? [];
    people.plans = sheet.plans ?? [];
    people.pools = sheet.pools ?? [];
    people.crews = sheet.crews ?? [];
    people.comments = sheet.comments ?? {};
    people.lines = sheet.lines ?? {};
    people.shares = sheet.shares ?? {};
    people.grades = sheet.grades ?? ['A', 'B', 'C'];
    people.retiredGrades = sheet.retiredGrades ?? [];
    people.periods = sheet.periods;
    people.settings = sheet.settings;
    people.watched = sheet.watched;
    people.role = sheet.role ?? 'clerk';
    people.editing = sheet.editing ?? [];
    people.lastBatch = sheet.lastBatch ?? null;
    people.descendants = sheet.descendants ?? { people: 0, dueTotal: '0.00', overdueTotal: '0.00' };
    selection.claims = [];
    selection.people = [];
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

  /** Clones the loaded sheet to another id, one never used; shows that id once it is made. */
  async function cloneSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (cloning) return; // a second submit before the first has answered
    sheetActionError = '';
    clonedTo = '';
    const to = cloneTo.trim();
    if (to === '') {
      sheetActionError = 'Type the id of the sheet to clone to.';
      return;
    }
    cloning = true;
    try {
      const res = await postJson<{ clonedTo: string }>(`/api/sheets/${encodeURIComponent(session.sheet)}/clone`, { toSheet: to });
      clonedTo = res.clonedTo;
    } catch {
      sheetActionError = 'The sheet could not be cloned: only a steward can clone it, and only to a sheet id never used.';
    } finally {
      cloning = false;
    }
  }

  /** Shows the loaded sheet as of a date ('' clears it): re-reads it from the store. */
  async function showAsOf(date: string): Promise<void> {
    if (settingAsOf) return; // a second press before the first has answered
    asOfError = '';
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      asOfError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const was = session.asOf;
    settingAsOf = true;
    session.asOf = date;
    try {
      sheetActionError = '';
      show(await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/load`, {}));
      if (date === '') asOfInput = '';
    } catch {
      session.asOf = was;
      asOfError = 'The sheet could not be shown as of that date.';
    } finally {
      settingAsOf = false;
    }
  }

  /** Shows the loaded sheet's figures as if its today were a date ('' clears it): re-reads it. */
  async function showPreview(date: string): Promise<void> {
    if (settingPreview) return; // a second press before the first has answered
    previewError = '';
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      previewError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const was = session.preview;
    settingPreview = true;
    session.preview = date;
    try {
      sheetActionError = '';
      show(await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheet)}/load`, {}));
      if (date === '') previewInput = '';
    } catch {
      session.preview = was;
      previewError = 'The sheet could not be previewed on that date.';
    } finally {
      settingPreview = false;
    }
  }

  function setPreview(event: SubmitEvent): void {
    event.preventDefault();
    void showPreview(previewInput.trim());
  }

  function setAsOf(event: SubmitEvent): void {
    event.preventDefault();
    void showAsOf(asOfInput.trim());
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
    void refreshLocale();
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
      clonedTo = '';
      const sheet = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
      await refreshLocale();
      await loadColumns(sheet.id);
      show(sheet);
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

  <form data-testid="user-locale-form" onsubmit={chooseLocale}>
    <label>
      Locale
      <select data-testid="user-locale" bind:value={localeInput} onchange={() => (localeError = '')}>
        {#each LOCALES as l (l)}<option value={l}>{l}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="user-locale-save" disabled={savingLocale}>Save locale</button>
    Current <strong data-testid="user-locale-current">{locale.current}</strong>
    {#if localeError}<p data-testid="user-locale-error">{localeError}</p>{/if}
  </form>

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
      <p>Today <strong data-testid="sheet-today">{session.realToday}</strong></p>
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
    <form data-testid="sheet-clone-form" onsubmit={cloneSheet}>
      <label>
        Clone to sheet id
        <input data-testid="sheet-clone-to" bind:value={cloneTo} oninput={() => (sheetActionError = '')} />
      </label>
      <button type="submit" data-testid="sheet-clone" disabled={cloning}>Clone sheet</button>
      Last clone made <strong data-testid="sheet-cloned-to">{clonedTo}</strong>
    </form>
    <p>Parent sheet <strong data-testid="sheet-parent">{people.settings.parent}</strong></p>
    <form data-testid="asof-form" onsubmit={setAsOf}>
      <p>As of <strong data-testid="sheet-asof">{session.asOf}</strong></p>
      <label>
        Show as of
        <input
          data-testid="asof-date"
          placeholder="yyyy-mm-dd"
          bind:value={asOfInput}
          oninput={() => (asOfError = '')}
        />
      </label>
      <button type="submit" data-testid="asof-set" disabled={settingAsOf}>Set as of</button>
      <button type="button" data-testid="asof-clear" disabled={settingAsOf} onclick={() => showAsOf('')}>Clear as of</button>
      {#if asOfError}<p data-testid="asof-error">{asOfError}</p>{/if}
    </form>
    <form data-testid="preview-form" onsubmit={setPreview}>
      <p>Preview <strong data-testid="sheet-preview">{session.preview}</strong></p>
      <label>
        Preview the figures on
        <input
          data-testid="preview-date"
          placeholder="yyyy-mm-dd"
          bind:value={previewInput}
          oninput={() => (previewError = '')}
        />
      </label>
      <button type="submit" data-testid="preview-set" disabled={settingPreview}>Set preview</button>
      <button type="button" data-testid="preview-clear" disabled={settingPreview} onclick={() => showPreview('')}>Clear preview</button>
      {#if previewError}<p data-testid="preview-error">{previewError}</p>{/if}
    </form>
    {#if sheetActionError}<p data-testid="sheet-error">{sheetActionError}</p>{/if}
    {#key session.sheet}<Header /><Dashboard /><Consolidated /><Rates /><Holidays /><VoidReasons /><Notes /><Templates /><Pools /><Crews /><SheetSettings /><Periods /><People /><Summary /><AuditViewer /><Activity /><Duplicates /><SnapshotCompare /><SheetCompare /><TreeSearch />{/key}
  {:else}
    <p data-testid="home-empty">Load a sheet to begin.</p>
  {/if}
{/if}
