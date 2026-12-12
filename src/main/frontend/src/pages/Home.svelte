<script lang="ts">
  import { session, signIn, loadSheet, setToday, archiveSheet, cloneSheet, setAsOf, setPreview } from '../state/session.svelte';
  import { view } from '../state/view.svelte';
  import { settings } from '../state/settings.svelte';
  import People from '../components/People.svelte';
  import Rates from '../components/Rates.svelte';
  import Periods from '../components/Periods.svelte';
  import ImportOpenings from '../components/ImportOpenings.svelte';
  import Holidays from '../components/Holidays.svelte';
  import Grades from '../components/Grades.svelte';
  import Notes from '../components/Notes.svelte';
  import VoidReasons from '../components/VoidReasons.svelte';
  import Templates from '../components/Templates.svelte';
  import GeneratePlans from '../components/GeneratePlans.svelte';
  import Pools from '../components/Pools.svelte';
  import Crews from '../components/Crews.svelte';
  import Settings from '../components/Settings.svelte';
  import Summary from '../components/Summary.svelte';
  import Header from '../components/Header.svelte';
  import Dashboard from '../components/Dashboard.svelte';
  import Consolidated from '../components/Consolidated.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';
  import UserLocale from '../components/UserLocale.svelte';
  import ColumnChooser from '../components/ColumnChooser.svelte';
  import Duplicates from '../components/Duplicates.svelte';
  import SnapshotCompare from '../components/SnapshotCompare.svelte';
  import SheetCompare from '../components/SheetCompare.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let todayInput = $state('');
  // A submit waiting for its answer, per form: another submit of that form meanwhile is ignored.
  // Loading a sheet is not guarded: it stores nothing, and a later load must always win.
  let todayBusy = false;
  let archiveBusy = false;

  async function archive(): Promise<void> {
    if (archiveBusy) return;
    sheetError = '';
    archiveBusy = true;
    try {
      await archiveSheet();
    } catch {
      sheetError = 'Could not archive the sheet.';
    } finally {
      archiveBusy = false;
    }
  }
  let signinBusy = false;

  // The clone form: the id to clone to, and the id of the last clone made from this screen.
  let cloneInput = $state('');
  let clonedTo = $state('');
  let cloneBusy = false;

  async function submitClone(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (cloneBusy) return;
    sheetError = '';
    clonedTo = '';
    const to = cloneInput.trim();
    if (!to) {
      sheetError = 'Type the id of the sheet to clone to.';
      return;
    }
    cloneBusy = true;
    try {
      clonedTo = await cloneSheet(to);
    } catch {
      sheetError = 'Could not clone the sheet to that id.';
    } finally {
      cloneBusy = false;
    }
  }

  let asofInput = $state('');
  let asofError = $state('');

  async function submitAsOf(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    asofError = '';
    const date = asofInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      asofError = 'Type a date (yyyy-mm-dd) to show the sheet as of.';
      return;
    }
    try {
      await setAsOf(date);
    } catch {
      asofError = 'Could not show the sheet as of that date.';
    }
  }

  async function clearAsOf(): Promise<void> {
    asofError = '';
    try {
      await setAsOf('');
    } catch {
      asofError = 'Could not show the sheet as it stands.';
    }
  }

  let previewInput = $state('');
  let previewError = $state('');

  async function submitPreview(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    previewError = '';
    const date = previewInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      previewError = 'Type a date (yyyy-mm-dd) to preview the sheet on.';
      return;
    }
    try {
      await setPreview(date);
    } catch {
      previewError = 'Could not preview the sheet on that date.';
    }
  }

  async function clearPreview(): Promise<void> {
    previewError = '';
    try {
      await setPreview('');
    } catch {
      previewError = 'Could not show the sheet for its own today.';
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (todayBusy) return;
    sheetError = '';
    if (!/^\d{4}-\d{2}-\d{2}$/.test(todayInput.trim())) {
      sheetError = 'Type a date (yyyy-mm-dd) for today.';
      return;
    }
    todayBusy = true;
    try {
      await setToday(todayInput.trim());
    } catch {
      sheetError = 'Could not change the sheet\'s today.';
    } finally {
      todayBusy = false;
    }
  }

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (signinBusy) return;
    signinError = '';
    if (!name.trim()) {
      signinError = 'Type a name to sign in.';
      return;
    }
    signinBusy = true;
    try {
      await signIn(name.trim());
    } catch {
      signinError = 'Could not sign in.';
    } finally {
      signinBusy = false;
    }
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    if (!sheetInput.trim()) {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    clonedTo = '';
    try {
      await loadSheet(sheetInput.trim());
    } catch {
      sheetError = 'Could not load that sheet.';
    }
  }
</script>

{#if !session.user}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>
      Name
      <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} />
    </label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <p>Signed in as <strong data-testid="current-user">{session.user}</strong></p>
  <UserLocale />
  <ColumnChooser />

  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>
      Sheet id
      <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} />
    </label>
    <button type="submit" data-testid="sheet-load">Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>

  {#if session.sheet}
    <Header />
    <Dashboard />
    <Consolidated />
    <p>Sheet: <strong data-testid="sheet-current-id">{session.loaded}</strong></p>
    <p>
      Archived: <strong data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</strong>
      <button type="button" data-testid="sheet-archive" onclick={archive}>Archive sheet</button>
    </p>
    <form data-testid="sheet-clone-form" onsubmit={submitClone}>
      <label>
        Clone to sheet id
        <input data-testid="sheet-clone-to" bind:value={cloneInput} oninput={() => (sheetError = '')} />
      </label>
      <button type="submit" data-testid="sheet-clone">Clone sheet</button>
      Last clone made: <strong data-testid="sheet-cloned-to">{clonedTo}</strong>
    </form>
    <p>Parent sheet: <strong data-testid="sheet-parent">{settings.values['parent'] ?? ''}</strong></p>
    <form data-testid="sheet-today-form" onsubmit={submitToday}>
      <p>Today: <strong data-testid="sheet-today">{session.today}</strong></p>
      <label>
        Change today
        <input
          type="date"
          data-testid="sheet-today-input"
          bind:value={todayInput}
          oninput={() => (sheetError = '')}
        />
      </label>
      <button type="submit" data-testid="sheet-today-save">Set today</button>
    </form>
    <form data-testid="asof-form" onsubmit={submitAsOf}>
      <p>As of: <strong data-testid="sheet-asof">{view.shown}</strong></p>
      <label>
        Show as of
        <input type="date" data-testid="asof-date" bind:value={asofInput} oninput={() => (asofError = '')} />
      </label>
      <button type="submit" data-testid="asof-set">Set as-of</button>
      <button type="button" data-testid="asof-clear" onclick={clearAsOf}>Clear as-of</button>
      {#if asofError}<p data-testid="asof-error" role="alert">{asofError}</p>{/if}
    </form>
    <form data-testid="preview-form" onsubmit={submitPreview}>
      <p>Preview: <strong data-testid="sheet-preview">{view.previewShown}</strong></p>
      <label>
        Preview as if today were
        <input type="date" data-testid="preview-date" bind:value={previewInput} oninput={() => (previewError = '')} />
      </label>
      <button type="submit" data-testid="preview-set">Set preview</button>
      <button type="button" data-testid="preview-clear" onclick={clearPreview}>Clear preview</button>
      {#if previewError}<p data-testid="preview-error" role="alert">{previewError}</p>{/if}
    </form>

    <Settings />
    <Rates />
    <Grades />
    <Periods />
    <ImportOpenings />
    <Holidays />
    <VoidReasons />
    <Notes />
    <Templates />
    <GeneratePlans />
    <People />
    <Pools />
    <Crews />
    <Summary />
    <Duplicates />
    <SnapshotCompare />
    <SheetCompare />
    <TreeSearch />
    <AuditViewer />
    <Activity />
  {:else}
    <p data-testid="home-empty">No sheet loaded yet.</p>
  {/if}
{/if}
