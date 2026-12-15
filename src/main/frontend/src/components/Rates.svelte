<script lang="ts">
  import { figure } from '../locale.svelte';
  import { GRADES, type Grade } from '../people.svelte';
  import { rates, rateOn, setRate, withdrawRate, importRates, previewRate, PCT, DATE, NA, type RatePreview } from '../rates.svelte';
  import { session, shownToday } from '../session.svelte';

  // The rate calendar: the first day of each month of the sheet's today's calendar year (YYYY-MM-01).
  const monthStarts = $derived.by(() => {
    const year = shownToday()?.slice(0, 4);
    if (!year) return [];
    return Array.from({ length: 12 }, (_, i) => `${year}-${String(i + 1).padStart(2, '0')}-01`);
  });

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let preview = $state<RatePreview | null>(null);
  let previewError = $state('');
  let previewing = 0; // the latest press: an answer to an earlier one is dropped

  /** The preview's inputs changed: its result and error no longer stand. */
  function previewChanged(): void {
    preview = null;
    previewError = '';
    previewing++;
  }

  async function runPreview(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    previewChanged();
    const press = previewing;
    if (!PCT.test(previewPct.trim())) {
      previewError = 'Type a rate of 0.00 or more, with up to two decimals.';
      return;
    }
    try {
      const result = await previewRate(previewGrade, previewPct.trim());
      if (press === previewing) preview = result;
    } catch {
      if (press === previewing) previewError = 'The rate could not be previewed.';
    }
  }

  // The import box: pasted lines of grade,rate[,from[,to]], all set or none, and how many the last import set;
  // the count is cleared while one runs, so two presses with the same result are told apart.
  let importText = $state('');
  let importSet = $state<number | null>(null);
  let importError = $state('');
  let importing = false; // an import is waiting for its answer: a second press is dropped

  async function submitImport(): Promise<void> {
    if (importing) return;
    importSet = null;
    importError = '';
    importing = true;
    try {
      importSet = await importRates(importText);
    } catch {
      importError = 'Those rates could not be imported: check every line (nothing was set).';
    } finally {
      importing = false;
    }
  }

  let withdrawing = false; // a withdrawal is waiting for its answer: a second press is dropped

  /** Withdraw a rate row's newest version; a refusal shows on the rate form's error. */
  async function withdraw(g: Grade, rowFrom: string | null): Promise<void> {
    if (withdrawing) return;
    error = '';
    withdrawing = true;
    try {
      await withdrawRate(g, rowFrom);
    } catch {
      error = 'The rate could not be withdrawn (only a steward may withdraw a rate).';
    } finally {
      withdrawing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    if (!PCT.test(pct.trim())) {
      error = 'Type a rate of 0.00 or more, with up to two decimals.';
      return;
    }
    const fromDate = from.trim();
    if (fromDate !== '' && !DATE.test(fromDate)) {
      error = 'Type a from-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    const toDate = to.trim();
    if (toDate !== '' && !DATE.test(toDate)) {
      error = 'Type a to-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    if (toDate !== '' && fromDate !== '' && toDate < fromDate) {
      error = 'The to-date cannot be before the from-date.';
      return;
    }
    submitting = true;
    try {
      await setRate(grade, pct.trim(), fromDate === '' ? null : fromDate, toDate === '' ? null : toDate);
      pct = '';
      from = '';
      to = '';
    } catch {
      error = 'The rate could not be set.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} /></label>
    <label>From <input type="date" data-testid="rate-form-from" bind:value={from} oninput={() => (error = '')} /></label>
    <label>To <input type="date" data-testid="rate-form-to" bind:value={to} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="rate-form-submit">Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="rate-preview-form" onsubmit={runPreview}>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Candidate rate % <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} oninput={previewChanged} /></label>
    <button type="submit" data-testid="rate-preview">Preview</button>
    {#if preview}
      <p>
        Claims whose due would change: <strong data-testid="rate-preview-count">{preview.count}</strong>;
        difference: <strong data-testid="rate-preview-diff">{figure(preview.diff)}</strong>
      </p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error" role="alert">{previewError}</p>{/if}
  </form>

  <div data-testid="import-rates-box">
    <label>
      Import rates (grade,rate,from,to per line)
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="button" data-testid="import-rates-submit" onclick={submitImport}>Import rates</button>
    {#if importSet !== null}Set <strong data-testid="import-rates-set">{importSet}</strong>{/if}
    {#if importError}<p data-testid="import-rates-error" role="alert">{importError}</p>{/if}
  </div>

  <table data-testid="rates-list">
    <thead><tr><th>Grade</th><th>From</th><th>To</th><th>Rate %</th><th>Versions</th><th></th></tr></thead>
    <tbody>
      {#each rates.list as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td>{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? ''}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{figure(r.pct)}</td>
          <td data-testid="rate-version">{r.version ?? ''}</td>
          <td><button type="button" data-testid="rate-withdraw" onclick={() => withdraw(r.grade, r.from)}>Withdraw</button></td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>
    Rates in force today:
    {#each GRADES as g (g)}
      {g} <strong data-testid="rate-current-{g}">{figure(rateOn(g, shownToday()) ?? NA)}</strong>{' '}
    {/each}
  </p>

  {#if monthStarts.length > 0}
    <table data-testid="rate-calendar">
      <caption>Rates in force on the first of each month</caption>
      <thead>
        <tr><th>Grade</th>{#each monthStarts as m (m)}<th>{m.slice(0, 7)}</th>{/each}</tr>
      </thead>
      <tbody>
        {#each GRADES as g (g)}
          <tr>
            <th>{g}</th>
            {#each monthStarts as m (m)}
              <td data-testid="rate-month-{g}-{m.slice(0, 7)}">{figure(rateOn(g, m) ?? NA)}</td>
            {/each}
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
