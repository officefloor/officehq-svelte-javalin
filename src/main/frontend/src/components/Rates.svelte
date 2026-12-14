<script lang="ts">
  import { GRADES, type Grade } from '../people.svelte';
  import { previewRate, rateOn, rates, setRate, validRate } from '../rates.svelte';
  import { money } from '../claims.svelte';
  import { session } from '../session.svelte';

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

  function previewChanged(): void {
    previewError = '';
  }

  /** Every rate, by grade, undated first, then by from-date. */
  const list = $derived(
    [...rates.list].sort((a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? '')),
  );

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
      {#each GRADES as g (g)}
        {@const rate = session.today === null ? null : rateOn(g, session.today)}
        <tr>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">{rate ?? 'n/a'}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rates-list">
    <thead>
      <tr><th>Grade</th><th>From</th><th>To</th><th>Rate %</th></tr>
    </thead>
    <tbody>
      {#each list as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td>{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? 'start'}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{r.rate}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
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

  <form data-testid="rate-preview-form" onsubmit={runPreview}>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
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
        difference: <span data-testid="rate-preview-diff">{preview.diff}</span>
      </p>
    {/if}
  </form>
</section>
