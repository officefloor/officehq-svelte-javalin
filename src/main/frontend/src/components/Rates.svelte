<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import { rates, setRate, withdrawRate, importRates, rateOf, rateOn, previewRate, PCT, NA, type RatePreview } from '../state/rates.svelte';
  import { GRADES, type Grade } from '../state/people.svelte';
  import { sheetToday } from '../state/session.svelte';

  // The rate calendar: the months (yyyy-mm) of the sheet's today's calendar year.
  const calendarMonths = $derived.by(() => {
    const year = sheetToday().slice(0, 4);
    return Array.from({ length: 12 }, (_, i) => `${year}-${String(i + 1).padStart(2, '0')}`);
  });

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  // The preview of a candidate rate: cleared whenever its grade or rate changes or it is pressed.
  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let preview = $state<RatePreview | null>(null);
  let previewError = $state('');
  let previewRun = 0;

  function resetPreview(): void {
    previewRun++;
    preview = null;
    previewError = '';
  }

  async function runPreview(): Promise<void> {
    resetPreview();
    const run = previewRun;
    const p = previewPct.trim();
    if (!PCT.test(p)) {
      previewError = 'Type a rate: a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    try {
      const result = await previewRate(previewGrade, p);
      if (run === previewRun) preview = result;
    } catch {
      if (run === previewRun) previewError = 'Could not preview the rate.';
    }
  }

  // The rate import box: the last import's count, cleared while the next one runs.
  let importText = $state('');
  let importError = $state('');
  let importSet = $state<number | null>(null);
  let importBusy = false;

  async function submitImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importBusy) return;
    importError = '';
    importSet = null;
    if (!importText.trim()) {
      importError = 'Paste lines of grade,rate,from,to.';
      return;
    }
    importBusy = true;
    try {
      importSet = await importRates(importText);
      importText = '';
    } catch {
      importError = 'Could not import the rates: check every line.';
    } finally {
      importBusy = false;
    }
  }

  // Withdrawing a rate's newest version: its refusal shows on the rate form's error.
  let withdrawBusy = false;

  async function withdraw(r: { grade: Grade; from: string | null }): Promise<void> {
    if (withdrawBusy) return;
    error = '';
    withdrawBusy = true;
    try {
      await withdrawRate(r.grade, r.from);
    } catch {
      error = 'Could not withdraw the rate: only a steward can withdraw one.';
    } finally {
      withdrawBusy = false;
    }
  }

  // By grade, then from-date, the rate from the start first.
  const sorted = $derived(
    [...rates.list].sort(
      (a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? ''),
    ),
  );

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const p = pct.trim();
    if (!PCT.test(p)) {
      error = 'Type a rate: a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const f = from.trim();
    if (f && !/^\d{4}-\d{2}-\d{2}$/.test(f)) {
      error = 'Type a from-date (yyyy-mm-dd), or leave it blank for a rate from the start.';
      return;
    }
    const t = to.trim();
    if (t && !/^\d{4}-\d{2}-\d{2}$/.test(t)) {
      error = 'Type a to-date (yyyy-mm-dd), or leave it blank for a rate with no end.';
      return;
    }
    if (t && f && t < f) {
      error = 'The to-date cannot be before the from-date.';
      return;
    }
    busy = true;
    try {
      await setRate(grade, p, f, t);
      pct = '';
      from = '';
      to = '';
    } catch {
      error = 'Could not set the rate.';
    } finally {
      busy = false;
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
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input type="date" data-testid="rate-form-from" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="rate-form-to" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit">Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="import-rates-form" onsubmit={submitImport}>
    <label>
      Import rates (grade,rate,from,to — one per line)
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit">Import rates</button>
    {#if importSet !== null}
      <span>Set <strong data-testid="import-rates-set">{importSet}</strong></span>
    {/if}
    {#if importError}<p data-testid="import-rates-error" role="alert">{importError}</p>{/if}
  </form>

  <div data-testid="rate-preview-form">
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={resetPreview}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Candidate rate (%)
      <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} oninput={resetPreview} />
    </label>
    <button type="button" data-testid="rate-preview" onclick={runPreview}>Preview</button>
    {#if preview}
      <p>
        Claims whose due would change: <strong data-testid="rate-preview-count">{preview.count}</strong>;
        difference: <strong data-testid="rate-preview-diff">{figure(preview.diff)}</strong>
      </p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error" role="alert">{previewError}</p>{/if}
  </div>

  <p data-testid="rate-current">
    In force today:
    {#each GRADES as g (g)}
      <span>{g} <strong data-testid="rate-current-{g}">{figure(rateOf(g) ?? NA)}</strong></span>{' '}
    {/each}
  </p>

  <table data-testid="rate-calendar">
    <caption>Rate on the first of each month</caption>
    <thead>
      <tr><th>Grade</th>{#each calendarMonths as m (m)}<th>{m}</th>{/each}</tr>
    </thead>
    <tbody>
      {#each GRADES as g (g)}
        <tr>
          <th>{g}</th>
          {#each calendarMonths as m (m)}
            <td data-testid="rate-month-{g}-{m}">{figure(rateOn(g, `${m}-01`) ?? NA)}</td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rate-list">
    <thead><tr><th>Grade</th><th>From</th><th>To</th><th>Rate (%)</th><th>Versions</th><th></th></tr></thead>
    <tbody>
      {#each sorted as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td data-testid="rate-grade">{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? 'start'}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{figure(r.pct)}</td>
          <td data-testid="rate-version">{r.version}</td>
          <td><button type="button" data-testid="rate-withdraw" onclick={() => withdraw(r)}>Withdraw</button></td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
