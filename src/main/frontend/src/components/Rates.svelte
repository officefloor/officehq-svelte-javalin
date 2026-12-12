<script lang="ts">
  import { GRADES, type Grade } from '../people.svelte';
  import { rateOf, setRate, PCT, NA } from '../rates.svelte';

  let grade = $state<Grade>('A');
  let pct = $state('');
  let formError = $state('');

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    const value = pct.trim();
    if (!PCT.test(value)) {
      formError = 'The rate must be a percent, 0.00 or more, with up to two decimals.';
      return;
    }
    try {
      await setRate(grade, value);
      pct = '';
    } catch {
      formError = 'Could not set the rate.';
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <form data-testid="rate-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} /></label>
    <button type="submit" data-testid="rate-form-submit">Set rate</button>
    {#if formError}<p data-testid="rate-form-error" role="alert">{formError}</p>{/if}
  </form>

  <table data-testid="rates-list">
    <thead><tr><th>Grade</th><th>Rate %</th></tr></thead>
    <tbody>
      {#each GRADES as g (g)}
        {@const current = rateOf(g)}
        {#if current !== undefined}
          <tr data-testid="rate-row-{g}-start">
            <td data-testid="rate-grade">{g}</td>
            <td data-testid="rate-pct">{current}</td>
          </tr>
        {/if}
      {/each}
    </tbody>
  </table>

  <p>
    {#each GRADES as g (g)}
      <span>Grade {g}: <strong data-testid="rate-current-{g}">{rateOf(g) ?? NA}</strong></span>{' '}
    {/each}
  </p>
</section>
