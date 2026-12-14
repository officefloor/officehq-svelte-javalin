<script lang="ts">
  import { GRADES, type Grade } from '../people.svelte';
  import { rateOf, setRate, validRate } from '../rates.svelte';

  let { sheet }: { sheet: string } = $props();

  let grade = $state<Grade>('A');
  let pct = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    if (!validRate(pct)) {
      error = 'A rate is a percent 0.00 or more, with up to two decimals.';
      return;
    }
    saving = true;
    try {
      await setRate(sheet, grade, pct.trim());
      pct = '';
    } catch {
      error = 'Could not set that rate.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h3>Rates</h3>
  <table data-testid="rates-list">
    <thead>
      <tr><th>Grade</th><th>Rate %</th></tr>
    </thead>
    <tbody>
      {#each GRADES as g (g)}
        {@const rate = rateOf(g)}
        <!-- A grade with a rate is its rate row (from the start); one without shows n/a. -->
        <tr data-testid={rate === null ? undefined : `rate-row-${g}-start`}>
          <td>{g}</td>
          <td data-testid="rate-current-{g}">
            {#if rate === null}n/a{:else}<span data-testid="rate-pct">{rate}</span>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate %
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
