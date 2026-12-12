<script lang="ts">
  import { session } from '../session.svelte';
  import { fig } from '../locale.svelte';
  import { type Grade } from '../api/people';
  import {
    importRates,
    isPct,
    previewRate,
    rateIn,
    setRate,
    withdrawRate,
    type Rate,
    type RatePreview,
    type RateWithdrawn,
  } from '../api/rates';

  // The sheet's rates — each grade's rate in force on the sheet's today, and every rate set, by
  // grade and from-date — with the form that sets one. Every rate the store returns goes to
  // `onsaved`, which keeps the sheet's rates; a withdrawn rate goes to `onwithdrawn`.
  let {
    sheetId,
    rates,
    inherited,
    today,
    onsaved,
    onwithdrawn,
  }: {
    sheetId: string;
    rates: Rate[];
    inherited: Rate[][];
    today: string;
    onsaved: (rate: Rate) => void;
    onwithdrawn: (withdrawn: RateWithdrawn) => void;
  } = $props();

  const sorted = $derived(
    [...rates].sort((a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? '')),
  );

  // The rate calendar's months: each month (YYYY-MM) of the calendar year of the sheet's today.
  const months = $derived(
    Array.from({ length: 12 }, (_, i) => `${today.slice(0, 4)}-${String(i + 1).padStart(2, '0')}`),
  );

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  let saving = $state(false);

  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let preview = $state<RatePreview | null>(null);
  let previewError = $state('');
  let previewing = $state(false);

  async function runPreview(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (previewing) return;
    preview = null; // the old count is gone while the preview runs
    previewError = '';
    if (!isPct(previewPct)) {
      previewError = 'A rate is a percent of 0.00 or more with at most two decimals.';
      return;
    }
    previewing = true;
    try {
      preview = await previewRate(sheetId, previewGrade, previewPct.trim());
    } catch {
      previewError = 'Could not preview this rate.';
    } finally {
      previewing = false;
    }
  }

  // The rate import box: lines of grade,rate,from,to, all checked first, then each set in order.
  let importText = $state('');
  let importError = $state('');
  let importSet = $state<number | null>(null);
  let importing = $state(false);

  async function submitImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return; // a second submit before the first has answered
    importError = '';
    importSet = null; // the old count is gone while the import runs
    if (importText.trim() === '') {
      importError = 'Paste at least one line of grade,rate,from,to.';
      return;
    }
    importing = true;
    try {
      const done = await importRates(sheetId, importText);
      done.rates.forEach(onsaved);
      importSet = done.set;
      importText = '';
    } catch {
      importError =
        'Nothing was set: check every line is grade,rate,from,to (grade one of the sheet\'s grades; a rate of 0.00 or more with at most two decimals; dates as YYYY-MM-DD, the to-date not before the from-date).';
    } finally {
      importing = false;
    }
  }

  function previewChanged(): void {
    previewError = '';
    preview = null; // the count shown is for the old grade and rate

  }

  // Withdrawing a rate (a steward only): its newest version goes, the one before it applies again.
  // A refusal shows in the rate form's error.
  let withdrawing = $state(false);

  async function withdraw(rate: Rate): Promise<void> {
    if (withdrawing) return;
    formError = '';
    withdrawing = true;
    try {
      onwithdrawn(await withdrawRate(sheetId, rate.grade, rate.from));
    } catch {
      formError = 'Could not withdraw this rate: only a steward can withdraw a rate.';
    } finally {
      withdrawing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    if (!isPct(pct)) {
      formError = 'A rate is a percent of 0.00 or more with at most two decimals.';
      return;
    }
    if (from.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from.trim())) {
      formError = 'Type a from-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    if (to.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to.trim())) {
      formError = 'Type a to-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    if (from.trim() !== '' && to.trim() !== '' && to.trim() < from.trim()) {
      formError = 'A to-date may not be before the from-date.';
      return;
    }
    saving = true;
    try {
      onsaved(await setRate(sheetId, { grade, pct: pct.trim(), from: from.trim(), to: to.trim() }));
      pct = '';
      from = '';
      to = '';
    } catch {
      formError = 'Could not set this rate.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h3>Rates</h3>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each session.grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (formError = '')} />
    </label>
    <label>
      From
      <input type="date" data-testid="rate-form-from" bind:value={from} oninput={() => (formError = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="rate-form-to" bind:value={to} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}
      <p role="alert" data-testid="rate-form-error">{formError}</p>
    {/if}
  </form>

  <form data-testid="import-rates-form" onsubmit={submitImport}>
    <label>
      Import rates (one per line: grade,rate,from,to)
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit" disabled={importing}>Import rates</button>
    {#if importSet !== null}
      <span>Set <strong data-testid="import-rates-set">{importSet}</strong></span>
    {/if}
    {#if importError}
      <p role="alert" data-testid="import-rates-error">{importError}</p>
    {/if}
  </form>

  <form data-testid="rate-preview-form" onsubmit={runPreview}>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each session.grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Candidate rate (%)
      <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} oninput={previewChanged} />
    </label>
    <button type="submit" data-testid="rate-preview" disabled={previewing}>Preview</button>
    {#if preview}
      <p>
        Claims changed: <span data-testid="rate-preview-count">{preview.count}</span>,
        difference: <span data-testid="rate-preview-diff">{fig(preview.diff)}</span>
      </p>
    {/if}
    {#if previewError}
      <p role="alert" data-testid="rate-preview-error">{previewError}</p>
    {/if}
  </form>

  <table data-testid="rate-current">
    <thead>
      <tr><th>Grade</th><th>Rate on {today} (%)</th></tr>
    </thead>
    <tbody>
      {#each session.grades as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">{fig(rateIn([rates, ...inherited], g, today)?.pct ?? 'n/a')}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rate-calendar">
    <thead>
      <tr>
        <th>Grade</th>
        {#each months as m (m)}<th>{m}</th>{/each}
      </tr>
    </thead>
    <tbody>
      {#each session.grades as g (g)}
        <tr>
          <td>{g}</td>
          {#each months as m (m)}
            <td data-testid="rate-month-{g}-{m}">{fig(rateIn([rates, ...inherited], g, `${m}-01`)?.pct ?? 'n/a')}</td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rate-list">
    <thead>
      <tr><th>Grade</th><th>From</th><th>To</th><th>Rate (%)</th><th>Versions</th><th></th></tr>
    </thead>
    <tbody>
      {#each sorted as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td>{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? 'start'}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{fig(r.pct)}</td>
          <td data-testid="rate-version">{r.version}</td>
          <td>
            <button type="button" data-testid="rate-withdraw" disabled={withdrawing} onclick={() => withdraw(r)}>
              Withdraw
            </button>
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
