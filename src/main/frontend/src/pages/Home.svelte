<script lang="ts">
  import { session, signIn, loadSheet, setToday, archiveSheet, cloneSheet } from '../session.svelte';
  import { loadPeople } from '../people.svelte';
  import { loadClaims } from '../claims.svelte';
  import { loadRates } from '../rates.svelte';
  import { loadPeriods } from '../periods.svelte';
  import { loadSettings, settings } from '../settings.svelte';
  import { loadHolidays } from '../holidays.svelte';
  import { loadNotes } from '../notes.svelte';
  import { loadVoidReasons } from '../voidReasons.svelte';
  import { loadGrades } from '../grades.svelte';
  import { loadTemplates } from '../templates.svelte';
  import { loadPools } from '../pools.svelte';
  import { loadCrews } from '../crews.svelte';
  import { loadPlans } from '../plans.svelte';
  import { loadDescendants } from '../consolidated.svelte';
  import Consolidated from '../components/Consolidated.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';
  import People from '../components/People.svelte';
  import Rates from '../components/Rates.svelte';
  import Grades from '../components/Grades.svelte';
  import Holidays from '../components/Holidays.svelte';
  import Notes from '../components/Notes.svelte';
  import VoidReasons from '../components/VoidReasons.svelte';
  import Templates from '../components/Templates.svelte';
  import Pools from '../components/Pools.svelte';
  import Crews from '../components/Crews.svelte';
  import Periods from '../components/Periods.svelte';
  import Settings from '../components/Settings.svelte';
  import Summary from '../components/Summary.svelte';
  import Compare from '../components/Compare.svelte';
  import Dashboard from '../components/Dashboard.svelte';
  import Header from '../components/Header.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import Duplicates from '../components/Duplicates.svelte';
  import SnapshotCompare from '../components/SnapshotCompare.svelte';
  import { asOf } from '../asof.svelte';
  import { preview } from '../preview.svelte';
  import { LOCALES, locale, saveLocale, type Locale } from '../locale.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  // The sheet whose contents the screen has read since it was loaded: its id shows only then, so the
  // id on screen never runs ahead of the rows (and their comments) it holds.
  let loadedSheet = $state<string | null>(null);
  let todayInput = $state('');
  let asofInput = $state('');
  let asofError = $state('');
  let previewInput = $state('');
  let previewError = $state('');
  // A form whose submit is waiting for its answer drops a second submit.
  const busy = { locale: false, today: false, signin: false, sheet: false, archive: false, asof: false, preview: false, clone: false };
  let cloneTo = $state('');
  // The id of the last clone made of the active sheet from this screen; cleared while a clone runs.
  let clonedTo = $state('');

  async function once(key: keyof typeof busy, run: () => Promise<void>): Promise<void> {
    if (busy[key]) return;
    busy[key] = true;
    try {
      await run();
    } finally {
      busy[key] = false;
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('today', async () => {
      sheetError = '';
      if (!/^\d{4}-\d{2}-\d{2}$/.test(todayInput.trim())) {
        sheetError = 'Type a date as YYYY-MM-DD.';
        return;
      }
      try {
        await setToday(todayInput.trim());
        // The dated settings shown are those in force on the sheet's today, so they follow it.
        // A new today may close periods past their grace days, so the periods are re-read too.
        if (session.sheet) await Promise.all([loadSettings(session.sheet), loadPeriods(session.sheet)]);
      } catch {
        sheetError = 'The date could not be set.';
      }
    });
  }

  async function archive(): Promise<void> {
    return once('archive', async () => {
      sheetError = '';
      try {
        await archiveSheet();
      } catch {
        sheetError = 'The sheet could not be archived.';
      }
    });
  }

  async function submitClone(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('clone', async () => {
      sheetError = '';
      clonedTo = '';
      const to = cloneTo.trim();
      if (to === '') {
        sheetError = 'Type the id of the sheet to clone to.';
        return;
      }
      try {
        clonedTo = await cloneSheet(to);
      } catch {
        sheetError = 'The sheet could not be cloned (a steward clones it, to a sheet id never used).';
      }
    });
  }

  let localeInput = $state<Locale>(locale.current);
  let localeError = $state('');

  async function submitLocale(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('locale', async () => {
      localeError = '';
      try {
        await saveLocale(session.user ?? '', localeInput);
      } catch {
        localeError = 'The locale could not be saved.';
      }
    });
  }

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('signin', async () => {
      signinError = '';
      if (name.trim() === '') {
        signinError = 'Type a name to sign in.';
        return;
      }
      try {
        await signIn(name.trim());
        localeInput = locale.current;
      } catch {
        signinError = 'Sign-in failed.';
      }
    });
  }

  /** Re-read the active sheet and everything on it (as of the screen's as-of date, if set). */
  async function reload(): Promise<void> {
    await loadSheet(session.sheet!);
    const sheet = session.sheet!;
    await Promise.all([loadPeople(sheet), loadClaims(sheet), loadRates(sheet), loadPeriods(sheet), loadSettings(sheet), loadHolidays(sheet), loadNotes(sheet), loadVoidReasons(sheet), loadGrades(sheet), loadTemplates(sheet), loadPools(sheet), loadCrews(sheet), loadPlans(sheet), loadDescendants(sheet)]);
  }

  async function submitAsOf(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('asof', async () => {
      asofError = '';
      const date = asofInput.trim();
      if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
        asofError = 'Type a date as YYYY-MM-DD.';
        return;
      }
      const was = asOf.date;
      asOf.date = date;
      try {
        await reload();
      } catch {
        asOf.date = was;
        asofError = 'The sheet could not be shown as of that date.';
      }
    });
  }

  async function clearAsOf(): Promise<void> {
    return once('asof', async () => {
      asofError = '';
      const was = asOf.date;
      asOf.date = null;
      try {
        await reload();
      } catch {
        asOf.date = was;
        asofError = 'The sheet could not be shown as it is now.';
      }
    });
  }

  async function submitPreview(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    return once('preview', async () => {
      previewError = '';
      const date = previewInput.trim();
      if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
        previewError = 'Type a date as YYYY-MM-DD.';
        return;
      }
      const was = preview.date;
      preview.date = date;
      try {
        await reload();
      } catch {
        preview.date = was;
        previewError = 'The sheet could not be previewed on that date.';
      }
    });
  }

  async function clearPreview(): Promise<void> {
    return once('preview', async () => {
      previewError = '';
      const was = preview.date;
      preview.date = null;
      try {
        await reload();
      } catch {
        preview.date = was;
        previewError = 'The sheet could not be shown at its today.';
      }
    });
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy.sheet) return;
    sheetError = '';
    if (sheetInput.trim() === '') {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    try {
      // Only the load itself (which may create the sheet) holds the form; re-reading its contents
      // does not, so the next load can follow as soon as this one has answered.
      await once('sheet', () => loadSheet(sheetInput.trim()));
      const sheet = session.sheet!;
      clonedTo = '';
      loadedSheet = null;
      await Promise.all([loadPeople(sheet), loadClaims(sheet), loadRates(sheet), loadPeriods(sheet), loadSettings(sheet), loadHolidays(sheet), loadNotes(sheet), loadVoidReasons(sheet), loadGrades(sheet), loadTemplates(sheet), loadPools(sheet), loadCrews(sheet), loadPlans(sheet), loadDescendants(sheet)]);
    } catch {
      sheetError = 'The sheet could not be loaded.';
    }
    loadedSheet = session.sheet;
  }
</script>

<Header />
{#if session.user === null}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>Name <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} /></label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>
  <form data-testid="user-locale-form" onsubmit={submitLocale}>
    <label>
      Locale
      <select data-testid="user-locale" bind:value={localeInput} onchange={() => (localeError = '')}>
        {#each LOCALES as l (l)}<option value={l}>{l}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="user-locale-save">Save locale</button>
    <span>In use <strong data-testid="user-locale-current">{locale.current}</strong></span>
    {#if localeError}<p data-testid="user-locale-error" role="alert">{localeError}</p>{/if}
  </form>
  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>Sheet id <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} /></label>
    <button type="submit" data-testid="sheet-load">Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>
  {#if session.sheet === null}
    <p data-testid="home-empty">Load a sheet to begin.</p>
  {:else}
    <p>Sheet <strong data-testid="sheet-current-id">{loadedSheet === session.sheet ? loadedSheet : ''}</strong></p>
    <p>Today <strong data-testid="sheet-today">{session.today}</strong></p>
    <form data-testid="sheet-today-form" onsubmit={submitToday}>
      <label>
        Change today
        <input type="date" data-testid="sheet-today-input" bind:value={todayInput} oninput={() => (sheetError = '')} />
      </label>
      <button type="submit" data-testid="sheet-today-save">Set today</button>
    </form>
    <form data-testid="asof-form" onsubmit={submitAsOf}>
      <label>
        As of
        <input type="date" data-testid="asof-date" bind:value={asofInput} oninput={() => (asofError = '')} />
      </label>
      <button type="submit" data-testid="asof-set">Show as of</button>
      <button type="button" data-testid="asof-clear" onclick={clearAsOf}>Show now</button>
      Showing as of <strong data-testid="sheet-asof">{asOf.date ?? ''}</strong>
      {#if asofError}<p data-testid="asof-error" role="alert">{asofError}</p>{/if}
    </form>
    <form data-testid="preview-form" onsubmit={submitPreview}>
      <label>
        Preview on
        <input type="date" data-testid="preview-date" bind:value={previewInput} oninput={() => (previewError = '')} />
      </label>
      <button type="submit" data-testid="preview-set">Preview</button>
      <button type="button" data-testid="preview-clear" onclick={clearPreview}>Stop preview</button>
      Previewing <strong data-testid="sheet-preview">{preview.date ?? ''}</strong>
      {#if previewError}<p data-testid="preview-error" role="alert">{previewError}</p>{/if}
    </form>
    <p>Parent sheet <strong data-testid="sheet-parent">{settings.parent ?? ''}</strong></p>
    <Consolidated />
    {#key session.sheet}<TreeSearch />{/key}
    <p>
      Archived <strong data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</strong>
      <button type="button" data-testid="sheet-archive" onclick={archive}>Archive sheet</button>
    </p>
    <form data-testid="sheet-clone-form" onsubmit={submitClone}>
      <label>Clone to sheet id <input data-testid="sheet-clone-to" bind:value={cloneTo} oninput={() => (sheetError = '')} /></label>
      <button type="submit" data-testid="sheet-clone">Clone sheet</button>
      Last clone made <strong data-testid="sheet-cloned-to">{clonedTo}</strong>
    </form>
    {#key `${session.sheet}|${asOf.date ?? ""}|${preview.date ?? ""}`}<Settings /><Rates /><Grades /><Holidays /><Notes /><VoidReasons /><Templates /><Pools /><Crews /><Periods /><People /><Summary /><Compare /><Dashboard /><AuditViewer /><Activity /><Duplicates /><SnapshotCompare />{/key}
  {/if}
{/if}
