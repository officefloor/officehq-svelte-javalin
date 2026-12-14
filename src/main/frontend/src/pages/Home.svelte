<script lang="ts">
  import { session, LOCALES, type Locale } from '../session.svelte';
  import { getJson, postJson, putJson, HttpError } from '../api/http';
  import People from '../components/People.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import PolicyViewer from '../components/PolicyViewer.svelte';
  import Activity from '../components/Activity.svelte';
  import SnapshotCompare from '../components/SnapshotCompare.svelte';
  import DuplicateClaims from '../components/DuplicateClaims.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';
  import SheetNotes from '../components/SheetNotes.svelte';

  let name = $state('');
  let signinError = $state('');
  let sheetInput = $state('');
  let sheetError = $state('');
  let loading = $state(false);
  let todayInput = $state('');
  let savingToday = $state(false);

  type SheetView = { id: string; today: string; archived: boolean; parent: string };
  let archived = $state(false);
  let archiving = $state(false);
  let cloneTo = $state('');
  let clonedTo = $state('');
  let cloning = $state(false);
  let asOfInput = $state('');
  let asOfError = $state('');
  let previewInput = $state('');
  let previewError = $state('');
  let localeInput = $state<Locale>('en');
  let localeError = $state('');
  let savingLocale = $state(false);

  /** Save the signed-in user's locale; the screen shows it once the store holds it. */
  async function saveLocale(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingLocale) return;
    localeError = '';
    savingLocale = true;
    try {
      const res = await putJson<{ locale: Locale }>('/api/me/locale', { locale: localeInput });
      session.locale = res.locale;
      localeInput = res.locale;
    } catch {
      localeError = 'The locale could not be saved.';
    } finally {
      savingLocale = false;
    }
  }

  /** Re-read the loaded sheet (as of the screen's date, when one is set). */
  async function reloadSheet(): Promise<void> {
    if (!session.sheet) return;
    const res = await getJson<SheetView>(`/api/sheets/${encodeURIComponent(session.sheet)}`);
    session.today = res.today;
    todayInput = res.today;
    archived = res.archived;
    session.parent = res.parent;
  }

  async function setAsOf(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    asOfError = '';
    const date = asOfInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(Date.parse(date))) {
      asOfError = 'Type a date as YYYY-MM-DD.';
      return;
    }
    await showAsOf(date);
  }

  async function showAsOf(date: string | null): Promise<void> {
    asOfError = '';
    session.asOf = date;
    try {
      await reloadSheet();
    } catch {
      asOfError = 'The sheet could not be shown as of that date.';
    }
  }

  /** Preview the sheet on this screen as if its today were the typed date. */
  function setPreview(event: SubmitEvent): void {
    event.preventDefault();
    previewError = '';
    const date = previewInput.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(Date.parse(date))) {
      previewError = 'Type a date as YYYY-MM-DD.';
      return;
    }
    session.preview = date;
  }

  function clearPreview(): void {
    previewError = '';
    session.preview = null;
  }

  async function signIn(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    signinError = '';
    try {
      const res = await postJson<{ name: string; locale: Locale }>('/api/signin', { name });
      session.user = res.name;
      session.locale = res.locale;
      localeInput = res.locale;
      localeError = '';
      session.hiddenColumns = [];
      session.preview = null;
      previewInput = '';
      previewError = '';
      session.sheet = null;
      session.shown = null;
    } catch {
      signinError = 'Type a name to sign in.';
    }
  }

  async function loadSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    sheetError = '';
    clonedTo = '';
    const id = sheetInput.trim();
    if (!id) {
      sheetError = 'Type a sheet id.';
      return;
    }
    loading = true;
    session.sheet = null;
    session.shown = null;
    session.today = null;
    try {
      const res = await getJson<SheetView>(`/api/sheets/${encodeURIComponent(id)}`);
      session.sheet = res.id;
      session.today = res.today;
      todayInput = res.today;
      archived = res.archived;
    session.parent = res.parent;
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
        e instanceof HttpError && e.status === 423
          ? 'The sheet is archived.'
          : e instanceof HttpError && e.status === 409
            ? 'The sheet is shown as of a date.'
            : 'Type a date as YYYY-MM-DD.';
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
    session.parent = res.parent;
    } catch (e) {
      sheetError =
        e instanceof HttpError && e.status === 423
          ? 'The sheet is already archived.'
          : 'Only a steward can archive the sheet.';
    } finally {
      archiving = false;
    }
  }

  async function cloneSheet(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (cloning || !session.sheet) return;
    sheetError = '';
    clonedTo = '';
    const to = cloneTo.trim();
    if (!to) {
      sheetError = 'Type the id of the sheet to clone to.';
      return;
    }
    cloning = true;
    try {
      const res = await postJson<{ from: string; to: string }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/clone`,
        { to },
      );
      clonedTo = res.to;
    } catch (e) {
      sheetError =
        e instanceof HttpError && e.status === 409
          ? 'That sheet is already in use; a clone needs a sheet never used.'
          : e instanceof HttpError && e.status === 403
            ? 'Only a steward can clone the sheet.'
            : e instanceof HttpError && e.status === 423
              ? 'The sheet is archived.'
              : 'The sheet could not be cloned.';
    } finally {
      cloning = false;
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
  <form data-testid="user-locale-form" onsubmit={saveLocale}>
    <label>
      Locale
      <select data-testid="user-locale" bind:value={localeInput} onchange={() => (localeError = '')}>
        {#each LOCALES as l (l)}<option value={l}>{l}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="user-locale-save" disabled={savingLocale}>Save locale</button>
    <span>Now <strong data-testid="user-locale-current">{session.locale}</strong></span>
    {#if localeError}<p data-testid="user-locale-error" role="alert">{localeError}</p>{/if}
  </form>
  <form data-testid="sheet-form" onsubmit={loadSheet}>
    <label>Sheet <input data-testid="sheet-id-input" bind:value={sheetInput} oninput={() => (sheetError = '')} /></label>
    <button type="submit" data-testid="sheet-load" disabled={loading}>Load</button>
    {#if sheetError}<p data-testid="sheet-error" role="alert">{sheetError}</p>{/if}
  </form>
  {#if session.sheet}
    <section data-testid="sheet">
      <h2>Sheet <span data-testid="sheet-current-id">{session.shown === session.sheet ? session.sheet : ''}</span></h2>
      <p>Today <strong data-testid="sheet-today">{session.today}</strong></p>
      <p>
        Archived <strong data-testid="sheet-archived">{archived ? 'yes' : 'no'}</strong>
        <button type="button" data-testid="sheet-archive" disabled={archiving} onclick={archiveSheet}>Archive sheet</button>
      </p>
      <form data-testid="sheet-clone-form" onsubmit={cloneSheet}>
        <label>
          Clone to
          <input
            data-testid="sheet-clone-to"
            bind:value={cloneTo}
            oninput={() => {
              sheetError = '';
              clonedTo = '';
            }}
          />
        </label>
        <button type="submit" data-testid="sheet-clone" disabled={cloning}>Clone sheet</button>
        Cloned to <strong data-testid="sheet-cloned-to">{clonedTo}</strong>
      </form>
      <p>Parent sheet <strong data-testid="sheet-parent">{session.parent}</strong></p>
      <form data-testid="asof-form" onsubmit={setAsOf}>
        <label>
          As of
          <input data-testid="asof-date" placeholder="YYYY-MM-DD" bind:value={asOfInput} oninput={() => (asOfError = '')} />
        </label>
        <button type="submit" data-testid="asof-set">Show as of</button>
        <button type="button" data-testid="asof-clear" onclick={() => showAsOf(null)}>Show now</button>
        Shown as of <strong data-testid="sheet-asof">{session.asOf ?? ''}</strong>
        {#if asOfError}<p data-testid="asof-error" role="alert">{asOfError}</p>{/if}
      </form>
      <form data-testid="preview-form" onsubmit={setPreview}>
        <label>
          Preview as if today were
          <input data-testid="preview-date" placeholder="YYYY-MM-DD" bind:value={previewInput} oninput={() => (previewError = '')} />
        </label>
        <button type="submit" data-testid="preview-set">Preview</button>
        <button type="button" data-testid="preview-clear" onclick={clearPreview}>Clear preview</button>
        Previewing <strong data-testid="sheet-preview">{session.preview ?? ''}</strong>
        {#if previewError}<p data-testid="preview-error" role="alert">{previewError}</p>{/if}
      </form>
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
      {#key `${session.asOf}|${session.preview}`}
        <People sheet={session.sheet} />
        <SheetNotes sheet={session.sheet} />
        <DuplicateClaims sheet={session.sheet} />
      {/key}
      {#key session.sheet}
        <AuditViewer sheet={session.sheet} />
        <PolicyViewer sheet={session.sheet} />
        <Activity sheet={session.sheet} />
        <SnapshotCompare sheet={session.sheet} />
      {/key}
      {#key session.sheet}
        <TreeSearch sheet={session.sheet} />
      {/key}
    </section>
  {:else}
    <p data-testid="sheet-none">No sheet loaded.</p>
  {/if}
{/if}
