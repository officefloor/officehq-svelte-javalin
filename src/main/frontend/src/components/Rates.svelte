<script lang="ts">
  import { GRADES, type Grade } from '../api/people';
  import { isPct, setRate, type Rate } from '../api/rates';

  // The sheet's rate for each grade, with the form that sets one. Every rate the store returns goes
  // to `onsaved`, which keeps the sheet's rates.
  let {
    sheetId,
    rates,
    onsaved,
  }: { sheetId: string; rates: Rate[]; onsaved: (rate: Rate) => void } = $props();

  const pctByGrade = $derived(new Map(rates.map((r) => [r.grade, r.pct])));

  let grade = $state<Grade>('A');
  let pct = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    if (!isPct(pct)) {
      formError = 'A rate is a percent of 0.00 or more with at most two decimals.';
      return;
    }
    saving = true;
    try {
      onsaved(await setRate(sheetId, { grade, pct: pct.trim() }));
      pct = '';
    } catch {
      formError = 'Could not set this rate.';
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
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each GRADES as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}
      <p role="alert" data-testid="rate-form-error">{formError}</p>
    {/if}
  </form>

  <table data-testid="rate-list">
    <thead>
      <tr><th>Grade</th><th>Rate (%)</th></tr>
    </thead>
    <tbody>
      {#each GRADES as g (g)}
        {@const current = pctByGrade.get(g)}
        <tr data-testid={current === undefined ? undefined : `rate-row-${g}-start`}>
          <td>{g}</td>
          <td data-testid="rate-current-{g}"><span data-testid="rate-pct">{current ?? 'n/a'}</span></td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
