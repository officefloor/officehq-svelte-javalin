<script lang="ts" module>
  /**
   * A grade's rate on the sheet: a percent with two decimals ("12.50"), in force from its from-date
   * (YYYY-MM-DD; null: from the beginning of time) until the grade's next one, or through its to-date
   * (null: no end).
   */
  export type Rate = { grade: string; rate: string; from: string | null; to: string | null };

  /**
   * The grade's rate in force on a date: the one with the latest from-date on or before it, or null;
   * null too when that rate's to-date is before the date.
   */
  export function rateOn(rates: Rate[], grade: string, date: string | null): string | null {
    let best: Rate | null = null;
    for (const r of rates) {
      if (r.grade !== grade) continue;
      if (r.from !== null && (date === null || r.from > date)) continue;
      if (best === null || (best.from ?? '') < (r.from ?? '')) best = r;
    }
    if (best === null || (best.to !== null && date !== null && best.to < date)) return null;
    return best.rate;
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
  let to = $state('');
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
    if (to.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(to.trim())) {
      error = 'A to-date is YYYY-MM-DD, or blank for no end.';
      return;
    }
    if (to.trim() !== '' && from.trim() !== '' && to.trim() < from.trim()) {
      error = 'A to-date is on or after the from-date.';
      return;
    }
    saving = true;
    try {
      onsaved(await putJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates`, {
        grade,
        rate: pct.trim(),
        from: from.trim(),
        to: to.trim(),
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
    <label>
      To
      <input data-testid="rate-form-to" placeholder="YYYY-MM-DD (blank: no end)" bind:value={to} oninput={() => (error = '')} />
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
        {#if r.to !== null}through <span data-testid="rate-to">{r.to}</span>{/if}
      </li>
    {/each}
  </ul>
</section>
