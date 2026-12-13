<script lang="ts">
  import { session, signIn, loadSheet, setToday, archiveSheet, cloneSheet, setAsOf, setPreview } from '../session.svelte';
  import People from '../components/People.svelte';
  import Header from '../components/Header.svelte';
  import Consolidated from '../components/Consolidated.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';
  import SnapshotCompare from '../components/SnapshotCompare.svelte';
  import SheetCompare from '../components/SheetCompare.svelte';
  import { releaseLocks } from '../claims.svelte';
  import { settings } from '../settings.svelte';
  import { locale, LOCALES, saveLocale, type Locale } from '../locale.svelte';

  let name = $state('');
  let sheetInput = $state('');
  let signinError = $state('');
  let sheetError = $state('');
  let todayInput = $state('');
  let asOfInput = $state('');
  let asOfError = $state('');
  let previewInput = $state('');
  let previewError = $state('');
  let cloneInput = $state('');
  // The locale chosen in the select, saved for the signed-in user with its button.
  let localeInput = $state<Locale>(locale.current);
  let localeError = $state('');
  $effect(() => {
    // Signing in shows the locale saved for the user.
    void session.user;
    localeInput = locale.current;
  });
  // The id of the last clone made from the sheet on screen ('' for none, or while a clone runs).
  let clonedTo = $state('');
  $effect(() => {
    // A sheet loaded (again) starts with no clone made.
    void session.loadCount;
    clonedTo = '';
  });
  // A submit still waiting for its answer: a second submit of the same form meanwhile is ignored.
  const pending = { locale: false, signIn: false, sheet: false, today: false, archive: false, clone: false, asOf: false, preview: false };

  async function once(key: keyof typeof pending, event: SubmitEvent, run: () => Promise<void>): Promise<void> {
    event.preventDefault();
    if (pending[key]) return;
    pending[key] = true;
    try {
      await run();
    } finally {
      pending[key] = false;
    }
  }

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    signinError = '';
    if (!name.trim()) {
      signinError = 'Type a name to sign in.';
      return;
    }
    try {
      await signIn(name);
    } catch {
      signinError = 'Could not sign in.';
    }
  }

  async function submitLocale(): Promise<void> {
    localeError = '';
    try {
      await saveLocale(localeInput);
    } catch {
      localeError = 'Could not save the locale.';
    }
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    if (!sheetInput.trim()) {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    try {
      await loadSheet(sheetInput.trim());
    } catch {
      sheetError = 'Could not load that sheet.';
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    const date = todayInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      sheetError = 'Type today as yyyy-mm-dd.';
      return;
    }
    try {
      const was = session.today;
      await setToday(date);
      // A new today releases every claim lock on the sheet, closing the editors open on it.
      if (session.today !== was) releaseLocks();
    } catch {
      sheetError = 'Could not change the sheet\'s today.';
    }
  }

  async function submitAsOf(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    asOfError = '';
    const date = asOfInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(Date.parse(`${date}T00:00:00Z`))) {
      asOfError = 'Type the as-of date as yyyy-mm-dd.';
      return;
    }
    try {
      await setAsOf(date);
    } catch {
      asOfError = 'Could not show the sheet as of that date.';
    }
  }

  async function clearAsOf(): Promise<void> {
    if (pending.asOf) return;
    pending.asOf = true;
    asOfError = '';
    try {
      await setAsOf('');
    } catch {
      asOfError = 'Could not show the sheet as it is now.';
    } finally {
      pending.asOf = false;
    }
  }

  async function submitPreview(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    previewError = '';
    const date = previewInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(Date.parse(`${date}T00:00:00Z`))) {
      previewError = 'Type the preview date as yyyy-mm-dd.';
      return;
    }
    try {
      await setPreview(date);
    } catch {
      previewError = 'Could not preview the sheet on that date.';
    }
  }

  async function clearPreview(): Promise<void> {
    if (pending.preview) return;
    pending.preview = true;
    previewError = '';
    try {
      await setPreview('');
    } catch {
      previewError = 'Could not show the sheet on its own today.';
    } finally {
      pending.preview = false;
    }
  }

  async function submitClone(): Promise<void> {
    if (pending.clone) return;
    pending.clone = true;
    sheetError = '';
    clonedTo = '';
    const sheet = session.sheet;
    try {
      const to = await cloneSheet(cloneInput.trim());
      if (session.sheet === sheet) clonedTo = to;
    } catch {
      sheetError = 'Could not clone the sheet: only a steward can, to an id never used.';
    } finally {
      pending.clone = false;
    }
  }

  async function submitArchive(): Promise<void> {
    if (pending.archive) return;
    pending.archive = true;
    sheetError = '';
    try {
      await archiveSheet();
    } catch {
      sheetError = 'Could not archive the sheet.';
    } finally {
      pending.archive = false;
    }
  }
</script>

<Header />

{#if !session.user}
  <form data-testid="signin-form" onsubmit={(e) => once('signIn', e, () => submitSignIn(e))}>
    <label>Name <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} /></label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>
  <form data-testid="user-locale-form" onsubmit={(e) => once('locale', e, submitLocale)}>
    <label>Locale
      <select data-testid="user-locale" bind:value={localeInput} onchange={() => (localeError = '')}>
        {#each LOCALES as l (l)}<option value={l}>{l}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="user-locale-save">Save locale</button>
    In use: <strong data-testid="user-locale-current">{locale.current}</strong>
    {#if localeError}<p data-testid="user-locale-error" role="alert">{localeError}</p>{/if}
  </form>
  <form data-testid="sheet-form" onsubmit={(e) => once('sheet', e, () => submitSheet(e))}>
    <label>Sheet id <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} /></label>
    <button type="submit" data-testid="sheet-load">Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>
  {#if session.sheet}
    <p>Sheet: <strong data-testid="sheet-current-id">{session.shown}</strong></p>
    <p>Today: <strong data-testid="sheet-today">{session.today}</strong></p>
    <form data-testid="sheet-today-form" onsubmit={(e) => once('today', e, () => submitToday(e))}>
      <label>Change today <input data-testid="sheet-today-input" placeholder="yyyy-mm-dd" bind:value={todayInput} oninput={() => (sheetError = '')} /></label>
      <button type="submit" data-testid="sheet-today-save">Set today</button>
    </form>
    <form data-testid="asof-form" onsubmit={(e) => once('asOf', e, () => submitAsOf(e))}>
      As of: <strong data-testid="sheet-asof">{session.asOf}</strong>
      <label>Show as of <input data-testid="asof-date" placeholder="yyyy-mm-dd" bind:value={asOfInput} oninput={() => (asOfError = '')} /></label>
      <button type="submit" data-testid="asof-set">Set as-of</button>
      <button type="button" data-testid="asof-clear" onclick={clearAsOf}>Clear as-of</button>
      {#if asOfError}<p data-testid="asof-error" role="alert">{asOfError}</p>{/if}
    </form>
    <!-- Every figure on this screen as if the sheet's today were the preview date; changes still use the real today. -->
    <form data-testid="preview-form" onsubmit={(e) => once('preview', e, () => submitPreview(e))}>
      Preview: <strong data-testid="sheet-preview">{session.preview}</strong>
      <label>Preview as if today were <input data-testid="preview-date" placeholder="yyyy-mm-dd" bind:value={previewInput} oninput={() => (previewError = '')} /></label>
      <button type="submit" data-testid="preview-set">Set preview</button>
      <button type="button" data-testid="preview-clear" onclick={clearPreview}>Clear preview</button>
      {#if previewError}<p data-testid="preview-error" role="alert">{previewError}</p>{/if}
    </form>
    <p>Parent sheet: <strong data-testid="sheet-parent">{settings.parent}</strong></p>
    <Consolidated />
    <TreeSearch />
    <SnapshotCompare />
    <SheetCompare />
    <p>
      Archived: <strong data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</strong>
      <button type="button" data-testid="sheet-archive" onclick={submitArchive}>Archive sheet</button>
    </p>
    <p>
      <label>Clone to <input data-testid="sheet-clone-to" bind:value={cloneInput} oninput={() => (sheetError = '')} /></label>
      <button type="button" data-testid="sheet-clone" onclick={submitClone}>Clone sheet</button>
      Last clone: <strong data-testid="sheet-cloned-to">{clonedTo}</strong>
    </p>
    <People />
  {:else}
    <p data-testid="home-empty">No sheet loaded.</p>
  {/if}
{/if}
