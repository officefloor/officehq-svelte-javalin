<script lang="ts">
  import { session } from '../session.svelte';
  import { archiveSheet, cloneSheet, loadSheet, setSheetToday } from '../api/sheets';
  import People from '../components/People.svelte';
  import Notes from '../components/Notes.svelte';
  import { PEOPLE_SORT_KEYS, type PeopleSortKey } from '../api/people';
  import Grades from '../components/Grades.svelte';
  import Settings from '../components/Settings.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';
  import Duplicates from '../components/Duplicates.svelte';
  import PolicyViewer from '../components/PolicyViewer.svelte';
  import { loadLocale, saveLocale } from '../api/user';
  import { LOCALES } from '../locale.svelte';
  import { COLUMNS, readColumns, resetColumns, setShown, shows } from '../columns.svelte';

  let signinName = $state('');

  // The locale chosen in the select, and why saving it was refused; the one in force is session.locale.
  let localeInput = $state('en');
  let localeError = $state('');
  let savingLocale = $state(false);
  let signinError = $state('');

  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  // Bumped on every sheet load, so the sheet's contents are re-read even when the same id loads.
  let loads = $state(0);
  // The id of the sheet whose contents are on screen: set once the loaded sheet's people and claims
  // have been read and shown, so the id shown never runs ahead of the sheet's contents.
  let shownId = $state('');

  // Whether retired people are listed: off when the screen is first opened, and left as it is by
  // loading a sheet.
  let showRetired = $state(false);
  // How this user's screen sorts the people listed; kept across sheet loads, like show-retired.
  let sortKey = $state<PeopleSortKey>('added');

  let todayInput = $state('');
  let sheetActionError = $state('');
  let savingToday = $state(false);

  // Whether the loaded sheet is archived; set by loading it and by archiving it.
  let archived = $state(false);
  let archiving = $state(false);

  // The id typed to clone the sheet to, and the id it was last cloned to (cleared on each press).
  let cloneInput = $state('');
  let clonedTo = $state('');
  let cloning = $state(false);

  // The as-of date typed in, and why setting it was refused; the date in force is session.asOf.
  let asOfInput = $state('');
  let asOfError = $state('');
  // The as-of date the shown sheet was read as of: it changes once the sheet has been re-read for
  // the new date, so what the screen shows (and exports) is the sheet as of the date it shows.
  let shownAsOf = $state('');
  let settingAsOf = $state(false);

  // The preview date typed in, and why setting it was refused; the date in force is session.preview.
  // While one is set every figure on this user's screen is worked out as if the sheet's today were
  // that date; every change still uses the sheet's real today.
  let previewInput = $state('');
  let previewError = $state('');
  // The preview date the shown sheet was read on (it changes once the sheet has been re-read).
  let shownPreview = $state('');
  let settingPreview = $state(false);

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
    session.today = '';
    session.asOf = '';
    shownAsOf = '';
    session.preview = '';
    shownPreview = '';
    session.locale = 'en';
    localeInput = 'en';
    shownId = '';
    resetColumns();
    void readLocale();
    void readColumns();
  }

  /** Re-reads the signed-in user's locale from the store. */
  async function readLocale(): Promise<void> {
    const user = session.user;
    try {
      const { locale } = await loadLocale();
      if (session.user === user && !savingLocale) {
        session.locale = locale;
        localeInput = locale;
      }
    } catch {
      // keep the locale shown
    }
  }

  async function changeLocale(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingLocale) return;
    localeError = '';
    savingLocale = true;
    try {
      const { locale } = await saveLocale(localeInput);
      session.locale = locale;
      localeInput = locale;
    } catch {
      localeError = `Could not save the locale ${localeInput}.`;
    } finally {
      savingLocale = false;
    }
  }

  function signOut(): void {
    session.user = '';
    session.sheetId = '';
    session.today = '';
    session.asOf = '';
    shownAsOf = '';
    session.preview = '';
    shownPreview = '';
    session.locale = 'en';
    resetColumns();
    shownId = '';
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
      await show(id);
    } catch {
      sheetError = `Could not load sheet ${id}.`;
    } finally {
      loading = false;
    }
  }

  /** Loads the sheet and shows it, as of the screen's as-of date when one is set. */
  async function show(id: string): Promise<void> {
    // a sheet started by the load begins on the today of the sheet on screen (the real date when
    // none is, or while the screen shows an as-of date in place of its today)
    const startOn = session.sheetId === '' || session.asOf !== '' ? '' : session.sheetToday;
    const [sheet] = await Promise.all([loadSheet(id, startOn), readLocale(), readColumns()]);
    session.sheetId = sheet.id;
    session.today = sheet.today;
    session.sheetToday = sheet.sheetToday;
    session.policyDate = sheet.policyDate;
    session.dated = sheet.dated;
    archived = sheet.archived;
    session.lastBatch = sheet.lastBatch;
    session.parent = sheet.parent;
    session.fiscalStartMonth = sheet.fiscalStartMonth;
    session.reviewSla = sheet.reviewSla;
    session.pendingSla = sheet.pendingSla;
    session.scoreMid = sheet.scoreMid;
    session.scoreHigh = sheet.scoreHigh;
    session.grades = sheet.grades;
    session.policyVersions = sheet.policyVersions;
    loads += 1;
    shownAsOf = session.asOf;
    shownPreview = session.preview;
    todayInput = sheet.sheetToday;
    sheetActionError = '';
    clonedTo = '';
  }

  /** Shows the sheet as of a date (blank: as it stands now), on this user's screen only. */
  async function changeAsOf(date: string): Promise<void> {
    if (settingAsOf) return;
    asOfError = '';
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      asOfError = 'Type an as-of date as YYYY-MM-DD.';
      return;
    }
    const was = session.asOf;
    settingAsOf = true;
    session.asOf = date;
    try {
      await show(session.sheetId);
    } catch {
      session.asOf = was;
      asOfError = date === '' ? 'Could not clear the as-of date.' : `Could not show the sheet as of ${date}.`;
    } finally {
      settingAsOf = false;
    }
  }

  function setAsOf(event: SubmitEvent): void {
    event.preventDefault();
    void changeAsOf(asOfInput.trim());
  }

  function clearAsOf(): void {
    asOfInput = '';
    void changeAsOf('');
  }

  /** Shows every figure as on a preview date (blank: on the sheet's today), on this user's screen only. */
  async function changePreview(date: string): Promise<void> {
    if (settingPreview) return;
    previewError = '';
    if (date !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      previewError = 'Type a preview date as YYYY-MM-DD.';
      return;
    }
    const was = session.preview;
    settingPreview = true;
    session.preview = date;
    try {
      await show(session.sheetId);
    } catch {
      session.preview = was;
      previewError = date === '' ? 'Could not clear the preview date.' : `Could not preview the sheet on ${date}.`;
    } finally {
      settingPreview = false;
    }
  }

  function setPreview(event: SubmitEvent): void {
    event.preventDefault();
    void changePreview(previewInput.trim());
  }

  function clearPreview(): void {
    previewInput = '';
    void changePreview('');
  }

  async function archive(): Promise<void> {
    if (archiving) return;
    sheetActionError = '';
    const sheetId = session.sheetId;
    archiving = true;
    try {
      const sheet = await archiveSheet(sheetId);
      if (session.sheetId === sheet.id) archived = sheet.archived;
    } catch {
      sheetActionError = 'Could not archive the sheet.';
    } finally {
      archiving = false;
    }
  }

  async function clone(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (cloning) return;
    sheetActionError = '';
    clonedTo = '';
    const to = cloneInput.trim();
    if (to === '') {
      sheetActionError = 'Type the id of the sheet to clone to.';
      return;
    }
    const sheetId = session.sheetId;
    cloning = true;
    try {
      const made = await cloneSheet(sheetId, to);
      if (session.sheetId === sheetId) clonedTo = made.to;
    } catch {
      if (session.sheetId === sheetId) sheetActionError = `Could not clone the sheet to ${to}.`;
    } finally {
      cloning = false;
    }
  }

  async function saveToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingToday) return; // a second submit before the first has answered
    const date = todayInput.trim();
    sheetActionError = '';
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      sheetActionError = 'Type a date as YYYY-MM-DD.';
      return;
    }
    const sheetId = session.sheetId;
    savingToday = true;
    try {
      const sheet = await setSheetToday(sheetId, date);
      if (session.sheetId === sheet.id) {
        session.sheetToday = sheet.sheetToday;
        // the figures stay on the preview date while one is set
        if (session.preview === '') session.today = sheet.today;
      }
    } catch {
      sheetActionError = `Could not set today to ${date}.`;
    } finally {
      savingToday = false;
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
    <form data-testid="user-locale-form" onsubmit={changeLocale}>
      <span>Locale <strong data-testid="user-locale-current">{session.locale}</strong></span>
      <label>
        Change to
        <select data-testid="user-locale" bind:value={localeInput} onchange={() => (localeError = '')}>
          {#each LOCALES as l (l)}
            <option value={l}>{l}</option>
          {/each}
        </select>
      </label>
      <button type="submit" data-testid="user-locale-save" disabled={savingLocale}>Save locale</button>
      {#if localeError}
        <p role="alert" data-testid="user-locale-error">{localeError}</p>
      {/if}
    </form>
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
      <h2>Sheet <span data-testid="sheet-current-id">{shownId}</span></h2>
      <form data-testid="sheet-today-form" onsubmit={saveToday}>
        <span>Today <strong data-testid="sheet-today">{session.sheetToday}</strong></span>
        <label>
          Change to
          <input
            type="date"
            data-testid="sheet-today-input"
            bind:value={todayInput}
            oninput={() => (sheetActionError = '')}
          />
        </label>
        <button type="submit" data-testid="sheet-today-save" disabled={savingToday}>Set today</button>
      </form>
      <p>
        Archived <strong data-testid="sheet-archived">{archived ? 'yes' : 'no'}</strong>
        <button type="button" data-testid="sheet-archive" disabled={archiving} onclick={archive}>
          Archive sheet
        </button>
      </p>
      <form data-testid="sheet-clone-form" onsubmit={clone}>
        <label>
          Clone to
          <input data-testid="sheet-clone-to" bind:value={cloneInput} oninput={() => (sheetActionError = '')} />
        </label>
        <button type="submit" data-testid="sheet-clone" disabled={cloning}>Clone sheet</button>
        <span>Cloned to <strong data-testid="sheet-cloned-to">{clonedTo}</strong></span>
      </form>
      <p>Parent sheet <strong data-testid="sheet-parent">{session.parent}</strong></p>
      <form data-testid="asof-form" onsubmit={setAsOf}>
        <span>As of <strong data-testid="sheet-asof">{shownAsOf}</strong></span>
        <label>
          Show as of
          <input type="date" data-testid="asof-date" bind:value={asOfInput} oninput={() => (asOfError = '')} />
        </label>
        <button type="submit" data-testid="asof-set" disabled={settingAsOf}>Set as-of</button>
        <button type="button" data-testid="asof-clear" disabled={settingAsOf} onclick={clearAsOf}>Clear</button>
        {#if asOfError}
          <p role="alert" data-testid="asof-error">{asOfError}</p>
        {/if}
      </form>
      <form data-testid="preview-form" onsubmit={setPreview}>
        <span>Preview <strong data-testid="sheet-preview">{shownPreview}</strong></span>
        <label>
          Preview on
          <input type="date" data-testid="preview-date" bind:value={previewInput} oninput={() => (previewError = '')} />
        </label>
        <button type="submit" data-testid="preview-set" disabled={settingPreview}>Set preview</button>
        <button type="button" data-testid="preview-clear" disabled={settingPreview} onclick={clearPreview}>Clear</button>
        {#if previewError}
          <p role="alert" data-testid="preview-error">{previewError}</p>
        {/if}
      </form>
      {#if sheetActionError}
        <p role="alert" data-testid="sheet-error">{sheetActionError}</p>
      {/if}
      <label>
        <input type="checkbox" data-testid="show-retired" bind:checked={showRetired} />
        Show retired
      </label>
      <label>
        Sort by
        <select data-testid="sort-by" bind:value={sortKey}>
          {#each PEOPLE_SORT_KEYS as key (key)}
            <option value={key}>{key}</option>
          {/each}
        </select>
      </label>
      <fieldset data-testid="people-columns">
        <legend>Columns shown</legend>
        {#each COLUMNS as column (column)}
          <label>
            <input type="checkbox" data-testid="column-{column}" checked={shows(column)}
              onchange={(e) => void setShown(column, e.currentTarget.checked)} />
            {column}
          </label>
        {/each}
      </fieldset>
      {#key loads}
        <People sheetId={session.sheetId} {showRetired} {sortKey} onready={(id) => {
          if (id === session.sheetId) shownId = id;
        }} />
        <Settings sheetId={session.sheetId} />
        <Grades sheetId={session.sheetId} />
        <Notes sheetId={session.sheetId} />
        <TreeSearch sheetId={session.sheetId} />
        <Duplicates sheetId={session.sheetId} />
        <PolicyViewer sheetId={session.sheetId} />
        <AuditViewer sheetId={session.sheetId} />
        <Activity sheetId={session.sheetId} />
      {/key}
    </section>
  {/if}
{/if}
