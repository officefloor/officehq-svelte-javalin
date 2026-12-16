<script lang="ts">
  import { session } from '../session.svelte';
  import { people, rateOn, type Grade, type Rate } from '../people.svelte';
  import { getJson, postJson } from '../api/http';

  const grades: Grade[] = ['A', 'B', 'C'];
  const PCT = /^\d{1,7}(\.\d{1,2})?$/;
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    if (!PCT.test(pct.trim())) {
      formError = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const fromDate = from.trim();
    if (fromDate !== '' && !DATE.test(fromDate)) {
      formError = 'Type the from-date as yyyy-mm-dd, or leave it blank.';
      return;
    }
    const toDate = to.trim();
    if (toDate !== '' && !DATE.test(toDate)) {
      formError = 'Type the to-date as yyyy-mm-dd, or leave it blank.';
      return;
    }
    if (fromDate !== '' && toDate !== '' && toDate < fromDate) {
      formError = 'The to-date must not be before the from-date.';
      return;
    }
    saving = true;
    try {
      people.rates = await postJson<Rate[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/rates`, { grade, pct: pct.trim(), from: fromDate, to: toDate });
    } catch {
      formError = 'The rate could not be set.';
    } finally {
      saving = false;
    }
  }

  let previewGrade = $state<Grade>('A');
  let previewPct = $state('');
  let previewError = $state('');
  let previewResult = $state<{ count: number; diff: string } | null>(null);
  let previewing = $state(false);

  function previewChanged(): void {
    previewError = '';
    previewResult = null;
  }

  async function preview(): Promise<void> {
    if (previewing) return;
    previewError = '';
    previewResult = null;
    const text = previewPct.trim();
    if (!PCT.test(text)) {
      previewError = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    previewing = true;
    try {
      previewResult = await getJson<{ count: number; diff: string }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/rates/preview?grade=${previewGrade}&pct=${encodeURIComponent(text)}`);
    } catch {
      previewError = 'The preview could not be made.';
    } finally {
      previewing = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <table data-testid="rates-list">
    <thead><tr><th>Grade</th><th>From</th><th>To</th><th>Rate (%)</th></tr></thead>
    <tbody>
      {#each people.rates as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td>{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? ''}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{r.pct}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>
    In force on {session.today}:
    {#each grades as g (g)}
      {g} <strong data-testid="rate-current-{g}">{rateOn(g, session.today) ?? 'n/a'}</strong>{' '}
    {/each}
  </p>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" bind:value={pct} oninput={() => (formError = '')} />
    </label>
    <label>
      From (yyyy-mm-dd, blank for always)
      <input data-testid="rate-form-from" bind:value={from} oninput={() => (formError = '')} />
    </label>
    <label>
      To (yyyy-mm-dd, blank for no end)
      <input data-testid="rate-form-to" bind:value={to} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}<p data-testid="rate-form-error">{formError}</p>{/if}
  </form>

  <div data-testid="rate-preview-panel">
    <h3>Preview a rate</h3>
    <label>
      Grade
      <select data-testid="rate-preview-grade" bind:value={previewGrade} onchange={previewChanged}>
        {#each grades as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-preview-pct" bind:value={previewPct} oninput={previewChanged} />
    </label>
    <button type="button" data-testid="rate-preview" disabled={previewing} onclick={preview}>Preview</button>
    {#if previewResult}
      <p>
        Claims whose due would change: <strong data-testid="rate-preview-count">{previewResult.count}</strong>,
        difference <strong data-testid="rate-preview-diff">{previewResult.diff}</strong>
      </p>
    {/if}
    {#if previewError}<p data-testid="rate-preview-error">{previewError}</p>{/if}
  </div>
</section>
