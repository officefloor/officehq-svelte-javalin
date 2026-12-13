<script lang="ts">
  import { grades } from '../grades.svelte';
  import { fig } from '../locale.svelte';
  import { session, figureDay } from '../session.svelte';
  import { type Grade } from '../people.svelte';
  import { HttpError } from '../api/http';
  import { rateOf, rateOn, ratesOf, setRate, importRates, withdrawRate, previewRate, showHundredths, PCT, NA } from '../rates.svelte';

  /** The months (yyyy-mm) of the sheet's today's calendar year. */
  const months = $derived.by(() => {
    const year = figureDay().slice(0, 4);
    return year ? Array.from({ length: 12 }, (_, i) => `${year}-${String(i + 1).padStart(2, '0')}`) : [];
  });

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let previewError = $state('');
  let preview = $state<{ count: number; diff: string } | null>(null);

  /** The form changed: its old result and error no longer apply. */
  function previewChanged(): void {
    previewError = '';
    preview = null;
  }

  function runPreview(event: SubmitEvent): void {
    event.preventDefault();
    previewChanged();
    const value = previewPct.trim();
    if (!PCT.test(value)) {
      previewError = 'The rate must be a percent, 0.00 or more, with up to two decimals.';
      return;
    }
    const grade = previewGrade;
    // Shown on the next frame, so a press with the same result is still told apart.
    requestAnimationFrame(() => {
      const r = previewRate(grade, value);
      preview = { count: r.count, diff: showHundredths(r.cents) };
    });
  }

  let importText = $state('');
  let importError = $state('');
  let importSet = $state<number | null>(null);
  let importing = false;

  /** The import box changed: its old result and error no longer apply. */
  function importChanged(): void {
    importError = '';
    importSet = null;
  }

  async function runImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importChanged();
    if (importText.trim() === '') {
      importError = 'Paste at least one line of grade,rate,from,to.';
      return;
    }
    importing = true;
    try {
      importSet = await importRates(importText);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      importError = message ? `No rate was set: ${message}.` : 'No rate was set.';
    } finally {
      importing = false;
    }
  }

  let withdrawing = false;

  async function withdraw(r: { grade: Grade; from: string | null }): Promise<void> {
    if (withdrawing) return;
    formError = '';
    withdrawing = true;
    try {
      await withdrawRate(r.grade, r.from);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      formError = message ? `Could not withdraw the rate: ${message}.` : 'Could not withdraw the rate.';
    } finally {
      withdrawing = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const value = pct.trim();
    if (!PCT.test(value)) {
      formError = 'The rate must be a percent, 0.00 or more, with up to two decimals.';
      return;
    }
    const fromValue = from.trim();
    if (fromValue && !/^\d{4}-\d{2}-\d{2}$/.test(fromValue)) {
      formError = 'The from-date must be a date, yyyy-mm-dd.';
      return;
    }
    const toValue = to.trim();
    if (toValue && !/^\d{4}-\d{2}-\d{2}$/.test(toValue)) {
      formError = 'The to-date must be a date, yyyy-mm-dd.';
      return;
    }
    if (fromValue && toValue && toValue < fromValue) {
      formError = 'The to-date must not be before the from-date.';
      return;
    }
    submitting = true;
    try {
      await setRate(grade, value, fromValue, toValue);
      pct = '';
      from = '';
      to = '';
    } catch {
      formError = 'Could not set the rate.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <form data-testid="rate-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each grades.list as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} /></label>
    <label>From <input data-testid="rate-form-from" type="date" bind:value={from} /></label>
    <label>To <input data-testid="rate-form-to" type="date" bind:value={to} /></label>
    <button type="submit" data-testid="rate-form-submit">Set rate</button>
    {#if formError}<p data-testid="rate-form-error" role="alert">{formError}</p>{/if}
  </form>

  <form data-testid="rate-preview-form" onsubmit={runPreview} oninput={previewChanged}>
    <label>Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each grades.list as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Candidate rate % <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} /></label>
    <button type="submit" data-testid="rate-preview">Preview</button>
    {#if preview}
      <p>Claims changed: <strong data-testid="rate-preview-count">{preview.count}</strong>,
        difference: <strong data-testid="rate-preview-diff">{fig(preview.diff)}</strong></p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error" role="alert">{previewError}</p>{/if}
  </form>

  <form data-testid="rate-import-form" onsubmit={runImport} oninput={importChanged}>
    <label>Paste rates, one per line: grade,rate,from,to
      <textarea data-testid="import-rates" rows="4" bind:value={importText}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit">Import rates</button>
    {#if importSet !== null}Set <strong data-testid="import-rates-set">{importSet}</strong>{/if}
    {#if importError}<p data-testid="import-rates-error" role="alert">{importError}</p>{/if}
  </form>

  <table data-testid="rates-list">
    <thead><tr><th>Grade</th><th>From</th><th>To</th><th>Rate %</th><th>Versions</th><th></th></tr></thead>
    <tbody>
      {#each grades.list as g (g)}
        {#each ratesOf(g) as r (r.from ?? 'start')}
          <tr data-testid="rate-row-{g}-{r.from ?? 'start'}">
            <td data-testid="rate-grade">{g}</td>
            <td data-testid="rate-from">{r.from ?? 'start'}</td>
            <td data-testid="rate-to">{r.to ?? ''}</td>
            <td data-testid="rate-pct">{fig(r.pct)}</td>
            <td data-testid="rate-version">{r.version ?? 1}</td>
            <td><button type="button" data-testid="rate-withdraw" onclick={() => withdraw(r)}>Withdraw</button></td>
          </tr>
        {/each}
      {/each}
    </tbody>
  </table>

  <p>In force on {figureDay()}:
    {#each grades.list as g (g)}
      <span>Grade {g}: <strong data-testid="rate-current-{g}">{fig(rateOf(g) ?? NA)}</strong></span>{' '}
    {/each}
  </p>

  <table data-testid="rate-calendar">
    <caption>Rate on the first day of each month of {figureDay().slice(0, 4)}</caption>
    <thead><tr><th>Grade</th>{#each months as m (m)}<th>{m}</th>{/each}</tr></thead>
    <tbody>
      {#each grades.list as g (g)}
        <tr>
          <th>{g}</th>
          {#each months as m (m)}
            <td data-testid="rate-month-{g}-{m}">{fig(rateOn(g, `${m}-01`) ?? NA)}</td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>
</section>
