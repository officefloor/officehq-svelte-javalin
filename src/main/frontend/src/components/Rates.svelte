<script lang="ts" module>
  export type Grade = 'A' | 'B' | 'C';
  // `from` is the date the rate applies from (yyyy-mm-dd); null when it applies from the start.
  export type Rate = { grade: Grade; from: string | null; pct: string };
  export const grades: Grade[] = ['A', 'B', 'C'];

  /**
   * The percent of the grade's rate in force on `date`: the one whose from-date is the latest on or
   * before it (a rate with no from-date applies from the start); undefined when none applies.
   */
  export function rateOn(rates: Rate[], grade: Grade, date: string): string | undefined {
    let best: Rate | undefined;
    for (const r of rates) {
      if (r.grade !== grade || (r.from !== null && r.from > date)) continue;
      if (best === undefined || (best.from ?? '') < (r.from ?? '')) best = r;
    }
    return best?.pct;
  }

  // A grade a person has from a date (yyyy-mm-dd); `from` is null for the first, which applies from the start.
  export type DatedGrade = { from: string | null; grade: Grade };

  /** The grade in force on `date`: the one whose from-date is the latest on or before it. */
  export function gradeOn(grades: DatedGrade[], date: string): Grade | undefined {
    let best: DatedGrade | undefined;
    for (const g of grades) {
      if (g.from !== null && g.from > date) continue;
      if (best === undefined || (best.from ?? '') < (g.from ?? '')) best = g;
    }
    return best?.grade;
  }

  /** Whether two rates are for the same grade and from-date. */
  export function sameKey(a: Rate, b: Rate): boolean {
    return a.grade === b.grade && a.from === b.from;
  }
</script>

<script lang="ts">
  import { postJson } from '../api/http';
  import { PERCENT } from '../money';

  // The sheet's rates, the one in force on the sheet's today for each grade, and the form that sets
  // one. `onset` hands a rate the server stored back to the owner of the rates.
  let {
    sheetId,
    rates,
    today,
    onset,
  }: { sheetId: string; rates: Rate[]; today: string; onset: (rate: Rate) => void } = $props();

  let formGrade = $state<Grade>('A');
  let formPct = $state('');
  let formFrom = $state('');
  let formError = $state('');
  let saving = $state(false);

  const sorted = $derived(
    [...rates].sort((a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? '')),
  );
  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/rates`);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const pct = formPct.trim();
    if (!PERCENT.test(pct) || Number(pct) > 100) {
      formError = 'Type a percent from 0.00 to 100.00, with up to two decimals.';
      return;
    }
    const from = formFrom.trim();
    if (from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      formError = 'Type a from-date as yyyy-mm-dd, or leave it empty for from the start.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<Rate>(path, { grade: formGrade, pct, from });
      if (path === base) {
        onset(saved);
        formPct = '';
        formFrom = '';
      }
    } catch {
      if (path === base) formError = 'The rate could not be set.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={formGrade} onchange={() => (formError = '')}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Percent
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={formPct} oninput={() => (formError = '')} />
    </label>
    <label>
      From
      <input data-testid="rate-form-from" placeholder="yyyy-mm-dd (empty: from the start)" bind:value={formFrom} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}<p data-testid="rate-form-error">{formError}</p>{/if}
  </form>

  <table data-testid="rates-list">
    <thead>
      <tr><th>Grade</th><th>Rate on {today} (%)</th></tr>
    </thead>
    <tbody>
      {#each grades as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">{rateOn(rates, g, today) ?? 'n/a'}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <ul data-testid="rate-rows">
    {#each sorted as r (`${r.grade}-${r.from ?? 'start'}`)}
      <li data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
        <span>{r.grade}</span> {r.from === null ? 'from the start' : `from ${r.from}`}:
        <span data-testid="rate-pct">{r.pct}</span>%
      </li>
    {/each}
  </ul>
</section>
