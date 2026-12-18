<script lang="ts">
  import { session, signIn } from '../session.svelte';
  import { getJson, postJson } from '../api/http';
  import { LOCALES, locale, type Locale } from '../locale.svelte';
  import People from '../components/People.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import Duplicates from '../components/Duplicates.svelte';

  let nameInput = $state('');
  let signinError = $state('');
  // The sheet id shown as loaded: set once the people of the sheet are on screen.
  let shownSheetId = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(0);
  let todayInput = $state('');
  let loaded = $state(0);
  // Off when the screen is first opened; loading a sheet leaves it as it is.
  let showRetired = $state(false);
  // The date typed for the as-of view; the one shown is session.asof (this screen's only).
  let asofInput = $state('');
  let asofError = $state('');
  // The date typed for the preview; the one shown is session.preview (this screen's only).
  let previewInput = $state('');
  let previewError = $state('');

  type Sheet = { id: string; today: string; archived: boolean };
  // Whether the loaded sheet is archived: everything stays visible, every change is refused.
  let archived = $state(false);
  // The id typed to clone the sheet to, and the last clone this screen made of the loaded sheet.
  let cloneInput = $state('');
  let clonedTo = $state('');
  // The locale chosen in the select; the one in use is locale.current (saved per user, per sheet).
  let localeInput = $state<Locale>('en');
  let localeError = $state('');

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
      const sheet = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
      const saved = await getJson<{ locale: Locale }>(`/api/sheets/${encodeURIComponent(sheet.id)}/locale`);
      if (ticket === loading) {
        locale.current = saved.locale;
        localeInput = saved.locale;
        localeError = '';
        session.sheetId = sheet.id;
        session.today = sheet.today;
        archived = sheet.archived;
        todayInput = sheet.today;
        clonedTo = '';
        loaded++;
      }
    } catch {
      if (ticket === loading) sheetError = 'The sheet could not be loaded.';
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    const today = todayInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(today)) {
      sheetError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    const ticket = ++loading;
    try {
      const sheet = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(session.sheetId)}/today`, { today });
      if (ticket === loading && sheet.id === session.sheetId) {
        session.today = sheet.today;
        archived = sheet.archived;
      }
    } catch {
      if (ticket === loading) sheetError = "The sheet's today could not be changed.";
    }
  }

  // Show the sheet as it stood at the end of a date (or as it is, cleared): every part re-reads it.
  function submitAsOf(event: SubmitEvent): void {
    event.preventDefault();
    asofError = '';
    const date = asofInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      asofError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    void showAsOf(date);
  }

  function clearAsOf(): void {
    asofError = '';
    asofInput = '';
    void showAsOf('');
  }

  // Whether the sheet was archived then is re-read with the as-of date; then every part re-reads.
  async function showAsOf(date: string): Promise<void> {
    session.asof = date;
    const id = session.sheetId;
    const ticket = ++loading;
    try {
      const sheet = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/load`, {});
      if (ticket === loading && sheet.id === session.sheetId) archived = sheet.archived;
    } catch {
      if (ticket === loading) sheetError = 'The sheet could not be loaded.';
    }
    loaded++;
  }

  // Show the sheet's current records as if its today were a date (or as they are, cleared).
  function submitPreview(event: SubmitEvent): void {
    event.preventDefault();
    previewError = '';
    const date = previewInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      previewError = 'Type a date as yyyy-mm-dd.';
      return;
    }
    session.preview = date;
    loaded++;
  }

  function clearPreview(): void {
    previewError = '';
    previewInput = '';
    session.preview = '';
    loaded++;
  }

  async function saveLocale(): Promise<void> {
    localeError = '';
    const id = session.sheetId;
    const ticket = ++loading;
    try {
      const saved = await postJson<{ locale: Locale }>(`/api/sheets/${encodeURIComponent(id)}/locale`, { locale: localeInput });
      if (ticket === loading && id === session.sheetId) locale.current = saved.locale;
    } catch {
      if (ticket === loading) localeError = 'The locale could not be saved.';
    }
  }

  async function archiveSheet(): Promise<void> {
    sheetError = '';
    const id = session.sheetId;
    const ticket = ++loading;
    try {
      const sheet = await postJson<Sheet>(`/api/sheets/${encodeURIComponent(id)}/archive`, {});
      if (ticket === loading && sheet.id === session.sheetId) archived = sheet.archived;
    } catch {
      if (ticket === loading) sheetError = 'The sheet could not be archived.';
    }
  }

  async function cloneSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    clonedTo = '';
    const to = cloneInput.trim();
    if (!to) {
      sheetError = 'Type a sheet id to clone to.';
      return;
    }
    const id = session.sheetId;
    const ticket = ++loading;
    try {
      const result = await postJson<{ from: string; to: string }>(
        `/api/sheets/${encodeURIComponent(id)}/clone`,
        { toSheet: to },
      );
      if (ticket === loading && id === session.sheetId) clonedTo = result.to;
    } catch {
      if (ticket === loading) sheetError = 'The sheet could not be cloned.';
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
    <p>Sheet: <strong data-testid="sheet-current-id">{shownSheetId}</strong></p>
    <p>
      Locale: <strong data-testid="user-locale-current">{locale.current}</strong>
      <label>
        Show figures as
        <select data-testid="user-locale" bind:value={localeInput} onchange={() => (localeError = '')}>
          {#each LOCALES as l (l)}<option value={l}>{l}</option>{/each}
        </select>
      </label>
      <button type="button" data-testid="user-locale-save" onclick={saveLocale}>Save locale</button>
      {#if localeError}<span data-testid="user-locale-error">{localeError}</span>{/if}
    </p>
    <form data-testid="sheet-today-form" onsubmit={submitToday}>
      Today: <strong data-testid="sheet-today">{session.today}</strong>
      <label>
        Change to
        <input
          type="date"
          data-testid="sheet-today-input"
          bind:value={todayInput}
          oninput={() => (sheetError = '')}
        />
      </label>
      <button type="submit" data-testid="sheet-today-save">Set today</button>
    </form>
    <p>
      Archived: <strong data-testid="sheet-archived">{archived ? 'yes' : 'no'}</strong>
      <button type="button" data-testid="sheet-archive" onclick={archiveSheet}>Archive sheet</button>
    </p>
    <form data-testid="sheet-clone-form" onsubmit={cloneSheet}>
      <label>
        Clone to sheet id
        <input data-testid="sheet-clone-to" bind:value={cloneInput} oninput={() => (sheetError = '')} />
      </label>
      <button type="submit" data-testid="sheet-clone">Clone sheet</button>
      Last clone made: <strong data-testid="sheet-cloned-to">{clonedTo}</strong>
    </form>

    <form data-testid="asof-form" onsubmit={submitAsOf}>
      As of: <strong data-testid="sheet-asof">{session.asof}</strong>
      <label>
        Show as of
        <input
          type="date"
          data-testid="asof-date"
          bind:value={asofInput}
          oninput={() => (asofError = '')}
        />
      </label>
      <button type="submit" data-testid="asof-set">Set as-of</button>
      <button type="button" data-testid="asof-clear" onclick={clearAsOf}>Clear as-of</button>
      {#if asofError}<p data-testid="asof-error">{asofError}</p>{/if}
    </form>

    <form data-testid="preview-form" onsubmit={submitPreview}>
      Preview: <strong data-testid="sheet-preview">{session.preview}</strong>
      <label>
        Preview today as
        <input
          type="date"
          data-testid="preview-date"
          bind:value={previewInput}
          oninput={() => (previewError = '')}
        />
      </label>
      <button type="submit" data-testid="preview-set">Set preview</button>
      <button type="button" data-testid="preview-clear" onclick={clearPreview}>Clear preview</button>
      {#if previewError}<p data-testid="preview-error">{previewError}</p>{/if}
    </form>

    <label>
      <input type="checkbox" data-testid="show-retired" bind:checked={showRetired} />
      Show retired
    </label>

    <People sheetId={session.sheetId} {loaded} {showRetired} onloaded={(id) => (shownSheetId = id)} />

    <Duplicates sheetId={session.sheetId} {loaded} />

    <AuditViewer sheetId={session.sheetId} {loaded} />
    <Activity sheetId={session.sheetId} {loaded} />
  {:else}
    <p data-testid="home-empty">Load a sheet to begin.</p>
  {/if}
{/if}
