<script lang="ts">
  import { GRADES, type Grade } from '../people.svelte';
  import { rates, setRate, PCT, NA } from '../rates.svelte';

  let grade = $state<Grade>('A');
  let pct = $state('');
  let error = $state('');

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    if (!PCT.test(pct.trim())) {
      error = 'Type a rate of 0.00 or more, with up to two decimals.';
      return;
    }
    try {
      await setRate(grade, pct.trim());
      pct = '';
    } catch {
      error = 'The rate could not be set.';
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="rate-form-submit">Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>

  <table data-testid="rates-list">
    <thead><tr><th>Grade</th><th>Rate %</th></tr></thead>
    <tbody>
      {#each GRADES as g (g)}
        {#if rates.byGrade[g] !== undefined}
          <tr data-testid="rate-row-{g}-start">
            <td>{g}</td>
            <td data-testid="rate-pct">{rates.byGrade[g]}</td>
          </tr>
        {/if}
      {/each}
    </tbody>
  </table>
  <p>
    Current rates:
    {#each GRADES as g (g)}
      {g} <strong data-testid="rate-current-{g}">{rates.byGrade[g] ?? NA}</strong>{' '}
    {/each}
  </p>
</section>
