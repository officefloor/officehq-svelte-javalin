<script lang="ts">
  import { gradeCodes } from '../state/grades.svelte';
  import { fig } from '../state/locale.svelte';
  import { session, viewDay } from '../state/session.svelte';
  import { type Grade, type Person } from '../api/people';
  import { money } from '../api/claims';
  import { DATE, PCT, importRates, rateOn, ratePreviewCents, setRate, withdrawRate, type Late, type Rate, type Rates } from '../api/rates';
  import { floor } from '../state/floor.svelte';

  let { rates, people, late, onchange }: {
    rates: Rates;
    /** The sheet's people as loaded, for the preview. */
    people: Person[];
    /** What a claim's live figures are worked out from, for the preview. */
    late: Late;
    onchange: (rates: Rates) => void;
  } = $props();

  // The preview: a grade and a candidate rate, worked out on what is loaded; nothing is saved.
  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let previewError = $state('');
  let preview = $state<{ count: number; diff: number } | null>(null);

  function clearPreview(): void {
    previewError = '';
    preview = null;
  }

  function runPreview(event: SubmitEvent): void {
    event.preventDefault();
    clearPreview();
    const wanted = previewPct.trim();
    if (!PCT.test(wanted)) {
      previewError = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    preview = ratePreviewCents(people, rates, previewGrade, wanted, floor.dated, late);
  }

  // The calendar: each month of the sheet's today's year, by its first day.
  const months = $derived.by(() => {
    const year = viewDay().slice(0, 4);
    return Array.from({ length: 12 }, (_, i) => `${year}-${String(i + 1).padStart(2, '0')}`);
  });

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing more
    error = '';
    const wanted = pct.trim();
    if (!PCT.test(wanted)) {
      error = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const fromDate = from.trim();
    if (fromDate && !DATE.test(fromDate)) {
      error = 'Type the from-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    const toDate = to.trim();
    if (toDate && !DATE.test(toDate)) {
      error = 'Type the to-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    if (toDate && fromDate && toDate < fromDate) {
      error = 'The to-date must not be before the from-date.';
      return;
    }
    saving = true;
    try {
      onchange(await setRate(session.sheet, grade, wanted, fromDate || null, toDate || null));
      pct = '';
      from = '';
      to = '';
    } catch {
      error = `Could not set the rate for grade ${grade}.`;
    } finally {
      saving = false;
    }
  }

  /** Withdraw a rate row's newest version; a refusal shows on the rate form's error. */
  async function withdraw(r: Rate): Promise<void> {
    if (saving) return;
    error = '';
    saving = true;
    try {
      onchange(await withdrawRate(session.sheet, r.grade, r.from));
    } catch {
      error = `Could not withdraw the rate for grade ${r.grade}.`;
    } finally {
      saving = false;
    }
  }

  // The import: lines of grade,rate,from,to, all set or none.
  let importText = $state('');
  /** How many rates the last import set; cleared while the next one runs. */
  let importSet = $state<number | null>(null);
  let importError = $state('');
  let importing = $state(false);

  async function submitImport(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importing) return;
    importSet = null;
    importError = '';
    if (!importText.trim()) {
      importError = 'Paste at least one line of grade,rate,from,to.';
      return;
    }
    importing = true;
    try {
      const result = await importRates(session.sheet, importText);
      onchange(result.rates);
      importText = '';
      importSet = result.set;
    } catch {
      importError = 'Could not import the rates; every line must be grade,rate,from,to as the rate form takes them. Nothing was set.';
    } finally {
      importing = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <ul data-testid="rates-list">
    {#each gradeCodes() as g (g)}
      <li>
        Grade {g}, in force today: <span data-testid="rate-current-{g}">{fig(rateOn(rates, g, viewDay()) ?? 'n/a')}</span>
        <ul>
          {#each rates.filter((r) => r.grade === g && r.level === 0) as r (r.from)}
            <li data-testid="rate-row-{g}-{r.from ?? 'start'}">
              <span data-testid="rate-pct">{fig(r.pct)}</span>% from {r.from ?? 'the start'}{#if r.to}
                through <span data-testid="rate-to">{r.to}</span>{/if}
              (version <span data-testid="rate-version">{r.version}</span>)
              <button type="button" data-testid="rate-withdraw" disabled={saving} onclick={() => withdraw(r)}>Withdraw</button>
            </li>
          {/each}
        </ul>
      </li>
    {/each}
  </ul>

  <table data-testid="rate-calendar">
    <caption>Rate on the first of each month</caption>
    <thead>
      <tr>
        <th scope="col">Grade</th>
        {#each months as m (m)}<th scope="col">{m}</th>{/each}
      </tr>
    </thead>
    <tbody>
      {#each gradeCodes() as g (g)}
        <tr>
          <th scope="row">{g}</th>
          {#each months as m (m)}
            <td data-testid="rate-month-{g}-{m}">{fig(rateOn(rates, g, `${m}-01`) ?? 'n/a')}</td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="rate-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each gradeCodes() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} />
    </label>
    <label>
      From (blank: from the start)
      <input type="date" data-testid="rate-form-from" bind:value={from} />
    </label>
    <label>
      To (blank: no end)
      <input type="date" data-testid="rate-form-to" bind:value={to} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="import-rates-form" onsubmit={submitImport} oninput={() => (importError = '')}>
    <label>
      Import rates (one per line: grade,rate,from,to)
      <textarea data-testid="import-rates" rows="4" bind:value={importText}></textarea>
    </label>
    <button type="submit" data-testid="import-rates-submit" disabled={importing}>Import rates</button>
    {#if importSet !== null}<p>Set <span data-testid="import-rates-set">{importSet}</span> rates</p>{/if}
    {#if importError}<p data-testid="import-rates-error" role="alert">{importError}</p>{/if}
  </form>

  <form data-testid="rate-preview-form" onsubmit={runPreview} oninput={clearPreview}>
    <label>
      Preview grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={clearPreview}>
        {#each gradeCodes() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Candidate rate (%)
      <input data-testid="rate-preview-pct" inputmode="decimal" bind:value={previewPct} />
    </label>
    <button type="submit" data-testid="rate-preview">Preview</button>
    {#if preview}
      <p>
        <span data-testid="rate-preview-count">{preview.count}</span> claims would change, by
        <span data-testid="rate-preview-diff">{fig(money(preview.diff))}</span>
      </p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error" role="alert">{previewError}</p>{/if}
  </form>
</section>
