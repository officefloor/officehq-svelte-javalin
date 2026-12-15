<script lang="ts">
  import { session, signIn, loadSheet, setToday, archiveSheet, cloneSheet, showAsOf, showPreview } from '../session.svelte';
  import { loadPeriods } from '../periods.svelte';
  import { settings } from '../settings.svelte';
  import People from '../components/People.svelte';
  import Rates from '../components/Rates.svelte';
  import Periods from '../components/Periods.svelte';
  import Roles from '../components/Roles.svelte';
  import Delegations from '../components/Delegations.svelte';
  import Holidays from '../components/Holidays.svelte';
  import Notes from '../components/Notes.svelte';
  import VoidReasons from '../components/VoidReasons.svelte';
  import Grades from '../components/Grades.svelte';
  import Pools from '../components/Pools.svelte';
  import Crews from '../components/Crews.svelte';
  import Templates from '../components/Templates.svelte';
  import Settings from '../components/Settings.svelte';
  import Summary from '../components/Summary.svelte';
  import ClassicSummary from '../components/ClassicSummary.svelte';
  import Counters from '../components/Counters.svelte';
  import StewardDashboard from '../components/StewardDashboard.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import Duplicates from '../components/Duplicates.svelte';
  import SnapshotCompare from '../components/SnapshotCompare.svelte';
  import SheetCompare from '../components/SheetCompare.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';
  import UserLocale from '../components/UserLocale.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  let todayInput = $state('');
  let savingToday = $state(false);
  let archiving = $state(false);
  let cloneInput = $state('');
  let cloning = $state(false);
  let clonedTo = $state('');
  let asOfInput = $state('');
  let asOfError = $state('');
  let showingAsOf = $state(false);

  /** Shows this screen as of a date (null: as the sheet stands); other users' screens are unaffected. */
  async function changeAsOf(date: string | null): Promise<void> {
    if (showingAsOf) return;
    asOfError = '';
    if (date !== null && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      asOfError = 'Type the as-of date as a date, yyyy-mm-dd.';
      return;
    }
    showingAsOf = true;
    try {
      await showAsOf(date);
    } catch {
      asOfError = 'Could not show the sheet as of that date.';
    } finally {
      showingAsOf = false;
    }
  }

  function submitAsOf(event: SubmitEvent): void {
    event.preventDefault();
    void changeAsOf(asOfInput.trim());
  }

  let previewInput = $state('');
  let previewError = $state('');
  let showingPreview = $state(false);

  /** Shows this screen's figures as if the sheet's today were a date (null: clears it); other users'
   *  screens are unaffected and every change still uses the sheet's real today. */
  async function changePreview(date: string | null): Promise<void> {
    if (showingPreview) return;
    previewError = '';
    if (date !== null && !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      previewError = 'Type the preview date as a date, yyyy-mm-dd.';
      return;
    }
    showingPreview = true;
    try {
      await showPreview(date);
    } catch {
      previewError = 'Could not preview the sheet on that date.';
    } finally {
      showingPreview = false;
    }
  }

  function submitPreview(event: SubmitEvent): void {
    event.preventDefault();
    void changePreview(previewInput.trim());
  }

  async function archive(): Promise<void> {
    if (archiving) return;
    sheetError = '';
    archiving = true;
    try {
      await archiveSheet();
    } catch {
      sheetError = 'Could not archive the sheet: only a steward can, and only once.';
    } finally {
      archiving = false;
    }
  }

  async function submitClone(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (cloning) return;
    sheetError = '';
    clonedTo = '';
    const to = cloneInput.trim();
    if (to === '') {
      sheetError = 'Type the sheet id to clone to.';
      return;
    }
    cloning = true;
    try {
      clonedTo = await cloneSheet(to);
    } catch {
      sheetError = 'Could not clone the sheet: only a steward can, and only to a sheet id never used.';
    } finally {
      cloning = false;
    }
  }

  async function submitSignIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    signinError = '';
    if (name.trim() === '') {
      signinError = 'Type a name to sign in.';
      return;
    }
    try {
      await signIn(name.trim());
    } catch {
      signinError = 'Could not sign in.';
    }
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    const id = sheetInput.trim();
    if (id === '') {
      sheetError = 'Type a sheet id to load.';
      return;
    }
    loading = true;
    try {
      await loadSheet(id);
    } catch {
      sheetError = 'Could not load that sheet.';
    } finally {
      loading = false;
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingToday) return;
    sheetError = '';
    const date = todayInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      sheetError = 'Type today as a date, yyyy-mm-dd.';
      return;
    }
    savingToday = true;
    try {
      await setToday(date);
      // A new today may close periods past their grace days; show them as the store holds them.
      if (session.sheet !== null) await loadPeriods(session.sheet).catch(() => {});
    } catch {
      sheetError = 'Could not change the sheet\'s today.';
    } finally {
      savingToday = false;
    }
  }
</script>

{#if session.user === null}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>
      Name
      <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} />
    </label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p data-testid="signin-error" role="alert">{signinError}</p>{/if}
  </form>
{:else}
  <header>
    Signed in as <strong data-testid="current-user">{session.user}</strong>
    <UserLocale />
  </header>
  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>
      Sheet id
      <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} />
    </label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>
  {#if session.sheet !== null}
    <section data-testid="sheet">
      <h2>Sheet <span data-testid="sheet-current-id">{session.loaded ?? ''}</span></h2>
      <form data-testid="sheet-today-form" onsubmit={submitToday}>
        Today <strong data-testid="sheet-today">{session.today}</strong>
        <label>
          Change to
          <input
            data-testid="sheet-today-input"
            placeholder="yyyy-mm-dd"
            bind:value={todayInput}
            oninput={() => (sheetError = '')}
          />
        </label>
        <button type="submit" data-testid="sheet-today-save" disabled={savingToday}>Set today</button>
      </form>
      <form data-testid="asof-form" onsubmit={submitAsOf}>
        As of <strong data-testid="sheet-asof">{session.asOf ?? ''}</strong>
        <label>
          Show as of
          <input
            data-testid="asof-date"
            placeholder="yyyy-mm-dd"
            bind:value={asOfInput}
            oninput={() => (asOfError = '')}
          />
        </label>
        <button type="submit" data-testid="asof-set" disabled={showingAsOf}>Set as-of</button>
        <button type="button" data-testid="asof-clear" disabled={showingAsOf} onclick={() => changeAsOf(null)}>
          Clear as-of
        </button>
        {#if asOfError}<p data-testid="asof-error" role="alert">{asOfError}</p>{/if}
      </form>
      <form data-testid="preview-form" onsubmit={submitPreview}>
        Preview <strong data-testid="sheet-preview">{session.preview ?? ''}</strong>
        <label>
          Preview as if today were
          <input
            data-testid="preview-date"
            placeholder="yyyy-mm-dd"
            bind:value={previewInput}
            oninput={() => (previewError = '')}
          />
        </label>
        <button type="submit" data-testid="preview-set" disabled={showingPreview}>Set preview</button>
        <button type="button" data-testid="preview-clear" disabled={showingPreview} onclick={() => changePreview(null)}>
          Clear preview
        </button>
        {#if previewError}<p data-testid="preview-error" role="alert">{previewError}</p>{/if}
      </form>
      <p>
        Parent sheet <strong data-testid="sheet-parent">{settings.values.parent ?? ''}</strong>
      </p>
      <p>
        Archived <strong data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</strong>
        <button type="button" data-testid="sheet-archive" disabled={archiving} onclick={archive}>
          Archive sheet
        </button>
      </p>
      <form data-testid="sheet-clone-form" onsubmit={submitClone}>
        <label>
          Clone to
          <input data-testid="sheet-clone-to" bind:value={cloneInput} oninput={() => (sheetError = '')} />
        </label>
        <button type="submit" data-testid="sheet-clone" disabled={cloning}>Clone sheet</button>
        Last clone <strong data-testid="sheet-cloned-to">{clonedTo}</strong>
      </form>
      {#key session.sheet}
        <Counters />
        <StewardDashboard />
        <Rates sheet={session.sheet} />
        <Periods sheet={session.sheet} />
        <Roles sheet={session.sheet} />
        <Delegations sheet={session.sheet} />
        <Holidays sheet={session.sheet} />
        <VoidReasons sheet={session.sheet} />
        <Grades sheet={session.sheet} />
        <Notes sheet={session.sheet} />
        <Templates sheet={session.sheet} />
        <Pools sheet={session.sheet} />
        <Crews sheet={session.sheet} />
        <Settings sheet={session.sheet} />
        <People sheet={session.sheet} />
        <Summary />
        <ClassicSummary />
        <TreeSearch sheet={session.sheet} />
        <AuditViewer sheet={session.sheet} />
        <Activity sheet={session.sheet} />
        <Duplicates sheet={session.sheet} />
        <SnapshotCompare sheet={session.sheet} />
        <SheetCompare />
      {/key}
    </section>
  {:else}
    <p data-testid="sheet-none">Load a sheet to begin.</p>
  {/if}
{/if}
