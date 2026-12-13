<script lang="ts" module>
  /** A grade's rate on the sheet: a percent with two decimals ("12.50"). */
  export type Rate = { grade: string; rate: string };
</script>

<script lang="ts">
  import { putJson } from '../api/http';
  import { validRate } from '../money';

  let {
    sheet,
    grades,
    rates,
    onsaved,
  }: { sheet: string; grades: string[]; rates: Rate[]; onsaved: (rates: Rate[]) => void } = $props();

  let grade = $state('A');
  let pct = $state('');
  let error = $state('');
  let saving = $state(false);

  const rateOf = $derived(new Map(rates.map((r) => [r.grade, r.rate])));

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    if (!validRate(pct)) {
      error = 'A rate is a percent of 0.00 or more with up to two decimals.';
      return;
    }
    saving = true;
    try {
      onsaved(await putJson<Rate[]>(`/api/sheets/${encodeURIComponent(sheet)}/rates`, { grade, rate: pct.trim() }));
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
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="rates-list">
    {#each grades as g (g)}
      <li>
        Grade {g}: <strong data-testid="rate-current-{g}">{rateOf.get(g) ?? 'n/a'}</strong>
      </li>
    {/each}
  </ul>
  <ul data-testid="rate-rows">
    {#each rates as r (r.grade)}
      <li data-testid="rate-row-{r.grade}-start">
        <span data-testid="rate-grade">{r.grade}</span> from start:
        <span data-testid="rate-pct">{r.rate}</span>
      </li>
    {/each}
  </ul>
</section>
