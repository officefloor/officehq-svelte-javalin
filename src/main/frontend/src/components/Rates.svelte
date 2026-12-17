<script lang="ts" module>
  export type Grade = 'A' | 'B' | 'C';
  export type Rate = { grade: Grade; pct: string };
  export const grades: Grade[] = ['A', 'B', 'C'];
</script>

<script lang="ts">
  import { postJson } from '../api/http';
  import { PERCENT } from '../money';

  // The sheet's rate for each grade and the form that sets one. `onset` hands a rate the server
  // stored back to the owner of the rates.
  let {
    sheetId,
    rates,
    onset,
  }: { sheetId: string; rates: Map<Grade, string>; onset: (rate: Rate) => void } = $props();

  let formGrade = $state<Grade>('A');
  let formPct = $state('');
  let formError = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/rates`);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    const pct = formPct.trim();
    if (!PERCENT.test(pct) || Number(pct) > 100) {
      formError = 'Type a percent from 0.00 to 100.00, with up to two decimals.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<Rate>(path, { grade: formGrade, pct });
      if (path === base) {
        onset(saved);
        formPct = '';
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
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}<p data-testid="rate-form-error">{formError}</p>{/if}
  </form>

  <table data-testid="rates-list">
    <thead>
      <tr><th>Grade</th><th>Rate (%)</th></tr>
    </thead>
    <tbody>
      {#each grades as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">{rates.get(g) ?? 'n/a'}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <ul data-testid="rate-rows">
    {#each grades as g (g)}
      {#if rates.has(g)}
        <li data-testid="rate-row-{g}-start">
          <span>{g}</span> from the start: <span data-testid="rate-pct">{rates.get(g)}</span>%
        </li>
      {/if}
    {/each}
  </ul>
</section>
