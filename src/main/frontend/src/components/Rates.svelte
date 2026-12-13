<script lang="ts" module>
  /**
   * A grade's rate on the sheet: a percent with two decimals ("12.50"), in force from its from-date
   * (YYYY-MM-DD; null: from the beginning of time) until the grade's next one.
   */
  export type Rate = { grade: string; rate: string; from: string | null };

  /** The grade's rate in force on a date: the one with the latest from-date on or before it, or null. */
  export function rateOn(rates: Rate[], grade: string, date: string | null): string | null {
    let best: Rate | null = null;
    for (const r of rates) {
      if (r.grade !== grade) continue;
      if (r.from !== null && (date === null || r.from > date)) continue;
      if (best === null || (best.from ?? '') < (r.from ?? '')) best = r;
    }
    return best?.rate ?? null;
  }
</script>

<script lang="ts">
  import { putJson } from '../api/http';
  import { validRate } from '../money';
  import { session } from '../session.svelte';

  let {
    sheet,
    grades,
    rates,
    onsaved,
  }: { sheet: string; grades: string[]; rates: Rate[]; onsaved: (rates: Rate[]) => void } = $props();

  let grade = $state('A');
  let pct = $state('');
  let from = $state('');
  let error = $state('');
  let saving = $state(false);


  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (!validRate(pct)) {
      error = 'A rate is a percent of 0.00 or more with up to two decimals.';
      return;
    }
    if (from.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from.trim())) {
      error = 'A from-date is YYYY-MM-DD, or blank for from the start.';
      return;
    }
    saving = true;
    try {
      onsaved(await putJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates`, {
        grade,
        rate: pct.trim(),
        from: from.trim(),
      }));
    } catch {
      error = 'The rate could not be saved.';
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
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" bind:value={pct} oninput={() => (error = '')} /></label>
    <label>
      From
      <input data-testid="rate-form-from" placeholder="YYYY-MM-DD (blank: from the start)" bind:value={from} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="rates-list">
    {#each grades as g (g)}
      <li>
        Grade {g}: <strong data-testid="rate-current-{g}">{rateOn(rates, g, session.today) ?? 'n/a'}</strong>
      </li>
    {/each}
  </ul>
  <ul data-testid="rate-rows">
    {#each rates as r (`${r.grade}-${r.from ?? 'start'}`)}
      <li data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
        <span data-testid="rate-grade">{r.grade}</span> from {r.from ?? 'start'}:
        <span data-testid="rate-pct">{r.rate}</span>
      </li>
    {/each}
  </ul>
</section>
