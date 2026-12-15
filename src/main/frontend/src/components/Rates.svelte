<script lang="ts">
  import { fig } from '../locale.svelte';
  import { type Grade } from '../people.svelte';
  import { sheetGrades } from '../grades.svelte';
  import { importRates, previewRate, rateOn, rates, setRate, validRate, withdrawRate } from '../rates.svelte';
  import { money } from '../claims.svelte';
  import { shownToday } from '../session.svelte';

  let { sheet }: { sheet: string } = $props();

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let previewError = $state('');
  let preview = $state<{ count: number; diff: string } | null>(null);

  /** Shows what a candidate rate for a grade would change; nothing is saved. */
  function runPreview(event: SubmitEvent): void {
    event.preventDefault();
    previewError = '';
    preview = null;
    if (!validRate(previewPct)) {
      previewError = 'A rate is a percent 0.00 or more, with up to two decimals.';
      return;
    }
    const grade = previewGrade;
    const rate = previewPct.trim();
    // cleared first, then shown, so two presses with the same result can be told apart
    setTimeout(() => {
      const r = previewRate(grade, rate);
      preview = { count: r.count, diff: money(r.diffCents) };
    }, 50);
  }

  let importText = $state('');
  let importError = $state('');
  let importSet = $state('');
  let importing = $state(false);

  /** Sets every pasted line of grade,rate,from,to, or none when any breaks the rate form's rules. */
  async function runImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importError = '';
    importSet = '';
    if (importText.trim() === '') {
      importError = 'Paste at least one line of grade,rate,from,to.';
      return;
    }
    importing = true;
    try {
      importSet = String(await importRates(sheet, importText));
    } catch {
      importError = 'Could not set those rates: every line needs a grade, a valid rate and valid dates.';
    } finally {
      importing = false;
    }
  }

  /** A changed candidate clears the error and the preview shown for the one before. */
  function previewChanged(): void {
    previewError = '';
    preview = null;
  }

  /** The twelve months (yyyy-mm) of the calendar year of the sheet's today; none without a today. */
  const months = $derived(
    shownToday() === null
      ? []
      : Array.from({ length: 12 }, (_, i) => `${shownToday()!.slice(0, 4)}-${String(i + 1).padStart(2, '0')}`),
  );

  /** Every rate, by grade, undated first, then by from-date. */
  const list = $derived(
    [...rates.list].sort((a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? '')),
  );

  let withdrawing = $state(false);

  /** Withdraws a rate row's newest version; a refusal shows the rate form's error. */
  async function withdraw(r: { grade: Grade; from: string | null }): Promise<void> {
    if (withdrawing) return;
    error = '';
    withdrawing = true;
    try {
      await withdrawRate(sheet, r.grade, r.from);
    } catch {
      error = 'Could not withdraw that rate: only a steward can withdraw a rate.';
    } finally {
      withdrawing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing
    error = '';
    if (!validRate(pct)) {
      error = 'A rate is a percent 0.00 or more, with up to two decimals.';
      return;
    }
    if (from.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from.trim())) {
      error = 'A from-date is yyyy-mm-dd, or blank to apply from the start.';
      return;
    }
    if (to.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to.trim())) {
      error = 'A to-date is yyyy-mm-dd, or blank for no end.';
      return;
    }
    if (from.trim() !== '' && to.trim() !== '' && to.trim() < from.trim()) {
      error = 'A to-date cannot be before the from-date.';
      return;
    }
    saving = true;
    try {
      await setRate(sheet, grade, pct.trim(), from.trim(), to.trim());
      pct = '';
      from = '';
      to = '';
    } catch {
      error = 'Could not set that rate.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h3>Rates</h3>
  <table data-testid="rates-current">
    <thead>
      <tr><th>Grade</th><th>Rate % today</th></tr>
    </thead>
    <tbody>
      {#each sheetGrades() as g (g)}
        {@const rate = shownToday() === null ? null : rateOn(g, shownToday())}
        <tr>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">{fig(rate ?? 'n/a')}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rates-calendar">
    <caption>Rate % on the first of each month</caption>
    <thead>
      <tr><th>Grade</th>{#each months as m (m)}<th>{m}</th>{/each}</tr>
    </thead>
    <tbody>
      {#each sheetGrades() as g (g)}
        <tr>
          <td>{g}</td>
          {#each months as m (m)}
            <td data-testid="rate-month-{g}-{m}">{fig(rateOn(g, `${m}-01`) ?? 'n/a')}</td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rates-list">
    <thead>
      <tr><th>Grade</th><th>From</th><th>To</th><th>Rate %</th><th>Versions</th><th></th></tr>
    </thead>
    <tbody>
      {#each list as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td>{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? 'start'}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{fig(r.rate)}</td>
          <td data-testid="rate-version">{r.version}</td>
          <td><button type="button" data-testid="rate-withdraw" disabled={withdrawing} onclick={() => withdraw(r)}>Withdraw</button></td>
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate %
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input data-testid="rate-form-from" type="date" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input data-testid="rate-form-to" type="date" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="import-rates-form" onsubmit={runImport}>
    <label>
      Lines of grade,rate,from,to
      <textarea data-testid="import-rates" rows="4" bind:value={importText} oninput={() => (importError = '')}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit" disabled={importing}>Set rates</button>
    <span>Set <strong data-testid="import-rates-set">{importSet}</strong></span>
    {#if importError}<p data-testid="import-rates-error" role="alert">{importError}</p>{/if}
  </form>

  <form data-testid="rate-preview-form" onsubmit={runPreview}>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Candidate rate %
      <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} oninput={previewChanged} />
    </label>
    <button type="submit" data-testid="rate-preview">Preview</button>
    {#if previewError}<p data-testid="rate-preview-error" role="alert">{previewError}</p>{/if}
    {#if preview}
      <p>
        Claims changed: <span data-testid="rate-preview-count">{preview.count}</span>,
        difference: <span data-testid="rate-preview-diff">{fig(preview.diff)}</span>
      </p>
    {/if}
  </form>
</section>
