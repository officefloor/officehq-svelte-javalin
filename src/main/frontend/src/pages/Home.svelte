<script lang="ts">
  import { locale, saveLocale, LOCALES } from '../locale.svelte';
  import { session, signIn, loadSheet, setToday, archiveSheet, cloneSheet, setAsOf, clearAsOf, setPreview, clearPreview } from '../session.svelte';
  import People from '../components/People.svelte';
  import Rates from '../components/Rates.svelte';
  import Periods from '../components/Periods.svelte';
  import ImportOpenings from '../components/ImportOpenings.svelte';
  import Rollover from '../components/Rollover.svelte';
  import Settings from '../components/Settings.svelte';
  import Delegations from '../components/Delegations.svelte';
  import Holidays from '../components/Holidays.svelte';
  import Grades from '../components/Grades.svelte';
  import Notes from '../components/Notes.svelte';
  import VoidReasons from '../components/VoidReasons.svelte';
  import Templates from '../components/Templates.svelte';
  import Pools from '../components/Pools.svelte';
  import Crews from '../components/Crews.svelte';
  import Summary from '../components/Summary.svelte';
  import Duplicates from '../components/Duplicates.svelte';
  import Dashboard from '../components/Dashboard.svelte';
  import Consolidated from '../components/Consolidated.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  let todayInput = $state('');
  let savingToday = $state(false);
  let archiving = $state(false);
  let cloneInput = $state('');
  let clonedTo = $state('');
  let cloning = $state(false);
  let asOfInput = $state('');
  let asOfError = $state('');
  let showingAsOf = $state(false);
  let previewInput = $state('');
  let previewError = $state('');
  let showingPreview = $state(false);
  let localeInput = $state('en');
  let localeError = $state('');
  let savingLocale = $state(false);

  // The select follows the saved locale until the user picks another.
  $effect(() => {
    localeInput = locale.current;
  });

  async function submitLocale(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingLocale) return; // a second submit before the first has answered
    localeError = '';
    savingLocale = true;
    try {
      await saveLocale(localeInput);
    } catch (e) {
      localeError = (e as Error).message;
    } finally {
      savingLocale = false;
    }
  }

  async function asOf(date: string | null): Promise<void> {
    if (showingAsOf) return; // a second press before the first has answered
    asOfError = '';
    showingAsOf = true;
    try {
      if (date === null) await clearAsOf();
      else await setAsOf(date);
    } catch (e) {
      asOfError = (e as Error).message;
    } finally {
      showingAsOf = false;
    }
  }

  function submitAsOf(event: SubmitEvent): void {
    event.preventDefault();
    void asOf(asOfInput);
  }

  async function preview(date: string | null): Promise<void> {
    if (showingPreview) return; // a second press before the first has answered
    previewError = '';
    showingPreview = true;
    try {
      if (date === null) await clearPreview();
      else await setPreview(date);
    } catch (e) {
      previewError = (e as Error).message;
    } finally {
      showingPreview = false;
    }
  }

  function submitPreview(event: SubmitEvent): void {
    event.preventDefault();
    void preview(previewInput);
  }

  async function archive(): Promise<void> {
    if (archiving) return; // a second press before the first has answered
    sheetError = '';
    archiving = true;
    try {
      await archiveSheet();
    } catch (e) {
      sheetError = (e as Error).message;
    } finally {
      archiving = false;
    }
  }

  async function submitClone(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (cloning) return; // a second submit before the first has answered
    sheetError = '';
    clonedTo = '';
    cloning = true;
    try {
      clonedTo = await cloneSheet(cloneInput);
    } catch (e) {
      sheetError = (e as Error).message;
    } finally {
      cloning = false;
    }
  }

  async function submitToday(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingToday) return; // a second submit before the first has answered
    sheetError = '';
    savingToday = true;
    try {
      await setToday(todayInput);
    } catch (e) {
      sheetError = (e as Error).message;
    } finally {
      savingToday = false;
    }
  }

  function submitSignIn(event: SubmitEvent): void {
    event.preventDefault();
    signinError = '';
    try {
      signIn(name);
    } catch (e) {
      signinError = (e as Error).message;
    }
  }

  async function submitSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (loading) return; // a second submit before the first has answered
    sheetError = '';
    clonedTo = '';
    loading = true;
    try {
      await loadSheet(sheetInput);
    } catch (e) {
      sheetError = (e as Error).message;
    } finally {
      loading = false;
    }
  }
</script>

{#if session.user === null}
  <form data-testid="signin-form" onsubmit={submitSignIn}>
    <label>Name <input data-testid="signin-name" bind:value={name} oninput={() => (signinError = '')} /></label>
    <button type="submit" data-testid="signin-submit">Sign in</button>
    {#if signinError}<p role="alert" data-testid="signin-error">{signinError}</p>{/if}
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
    <button type="submit" data-testid="user-locale-save" disabled={savingLocale}>Save locale</button>
    <span>Locale <strong data-testid="user-locale-current">{locale.current}</strong></span>
    {#if localeError}<p role="alert" data-testid="user-locale-error">{localeError}</p>{/if}
  </form>

  <form data-testid="sheet-form" onsubmit={submitSheet}>
    <label>Sheet <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} /></label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}<p role="alert" data-testid="sheet-error">{sheetError}</p>{/if}
  </form>

  {#if session.sheet === null}
    <p data-testid="home-empty">No sheet loaded.</p>
  {:else}
    <p>Sheet <strong data-testid="sheet-current-id">{session.sheet}</strong></p>
    <p>Today <strong data-testid="sheet-today">{session.sheetToday}</strong></p>
    <p>
      Archived <strong data-testid="sheet-archived">{session.archived ? 'yes' : 'no'}</strong>
      <button type="button" data-testid="sheet-archive" disabled={archiving} onclick={archive}>Archive sheet</button>
    </p>
    <form data-testid="sheet-clone-form" onsubmit={submitClone}>
      <label>
        Clone to
        <input data-testid="sheet-clone-to" bind:value={cloneInput} oninput={() => (sheetError = '')} />
      </label>
      <button type="submit" data-testid="sheet-clone" disabled={cloning}>Clone sheet</button>
      <span>Last clone made <strong data-testid="sheet-cloned-to">{clonedTo}</strong></span>
    </form>
    <p>Parent sheet <strong data-testid="sheet-parent">{session.parent}</strong></p>
    <Consolidated />
    <form data-testid="sheet-today-form" onsubmit={submitToday}>
      <label>
        Set today
        <input data-testid="sheet-today-input" placeholder="YYYY-MM-DD" bind:value={todayInput} oninput={() => (sheetError = '')} />
      </label>
      <button type="submit" data-testid="sheet-today-save" disabled={savingToday}>Save</button>
    </form>
    <form data-testid="asof-form" onsubmit={submitAsOf}>
      <label>
        As of
        <input data-testid="asof-date" placeholder="YYYY-MM-DD" bind:value={asOfInput} oninput={() => (asOfError = '')} />
      </label>
      <button type="submit" data-testid="asof-set" disabled={showingAsOf}>Show as of</button>
      <button type="button" data-testid="asof-clear" disabled={showingAsOf} onclick={() => asOf(null)}>Clear</button>
      <span>Showing as of <strong data-testid="sheet-asof">{session.asOf ?? ''}</strong></span>
      {#if asOfError}<p role="alert" data-testid="asof-error">{asOfError}</p>{/if}
    </form>
    <form data-testid="preview-form" onsubmit={submitPreview}>
      <label>
        Preview as if today were
        <input data-testid="preview-date" placeholder="YYYY-MM-DD" bind:value={previewInput} oninput={() => (previewError = '')} />
      </label>
      <button type="submit" data-testid="preview-set" disabled={showingPreview}>Preview</button>
      <button type="button" data-testid="preview-clear" disabled={showingPreview} onclick={() => preview(null)}>Clear</button>
      <span>Previewing <strong data-testid="sheet-preview">{session.preview ?? ''}</strong></span>
      {#if previewError}<p role="alert" data-testid="preview-error">{previewError}</p>{/if}
    </form>

    {#key session.sheet}
      <Rates sheet={session.sheet} />
      <Settings sheet={session.sheet} />
      <Delegations sheet={session.sheet} />
      <Holidays sheet={session.sheet} />
      <Grades sheet={session.sheet} />
      <Notes sheet={session.sheet} />
      <VoidReasons sheet={session.sheet} />
      <Templates sheet={session.sheet} />
      <Pools sheet={session.sheet} />
      <Crews sheet={session.sheet} />
      <Periods sheet={session.sheet} />
      <ImportOpenings sheet={session.sheet} />
      <Rollover sheet={session.sheet} />
      <People sheet={session.sheet} />
      <Summary />
      <Duplicates />
      <Dashboard />
      <TreeSearch sheet={session.sheet} />
      <AuditViewer sheet={session.sheet} />
      <Activity sheet={session.sheet} />
    {/key}
  {/if}
{/if}
