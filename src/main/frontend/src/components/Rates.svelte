<script lang="ts">
  import { GRADES, type Grade } from '../api/people';
  import { isPct, rateOn, setRate, type Rate } from '../api/rates';

  // The sheet's rates — each grade's rate in force on the sheet's today, and every rate set, by
  // grade and from-date — with the form that sets one. Every rate the store returns goes to
  // `onsaved`, which keeps the sheet's rates.
  let {
    sheetId,
    rates,
    today,
    onsaved,
  }: { sheetId: string; rates: Rate[]; today: string; onsaved: (rate: Rate) => void } = $props();

  const sorted = $derived(
    [...rates].sort((a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? '')),
  );

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    if (!isPct(pct)) {
      formError = 'A rate is a percent of 0.00 or more with at most two decimals.';
      return;
    }
    if (from.trim() !== '' && !/^\d{4}-\d{2}-\d{2}$/.test(from.trim())) {
      formError = 'Type a from-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    saving = true;
    try {
      onsaved(await setRate(sheetId, { grade, pct: pct.trim(), from: from.trim() }));
      pct = '';
      from = '';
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
    <label>
      From
      <input type="date" data-testid="rate-form-from" bind:value={from} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if formError}
      <p role="alert" data-testid="rate-form-error">{formError}</p>
    {/if}
  </form>

  <table data-testid="rate-current">
    <thead>
      <tr><th>Grade</th><th>Rate on {today} (%)</th></tr>
    </thead>
    <tbody>
      {#each GRADES as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">{rateOn(rates, g, today)?.pct ?? 'n/a'}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <table data-testid="rate-list">
    <thead>
      <tr><th>Grade</th><th>From</th><th>Rate (%)</th></tr>
    </thead>
    <tbody>
      {#each sorted as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td>{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? 'start'}</td>
          <td data-testid="rate-pct">{r.pct}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
