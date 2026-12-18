<script lang="ts">
  import { session } from '../state/session.svelte';
  import { GRADES, type Grade } from '../api/people';
  import { PCT, setRate, type Rates } from '../api/rates';

  let { rates, onchange }: { rates: Rates; onchange: (rates: Rates) => void } = $props();

  let grade = $state<Grade>('A');
  let pct = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    const wanted = pct.trim();
    if (!PCT.test(wanted)) {
      error = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    saving = true;
    try {
      onchange(await setRate(session.sheet, grade, wanted));
      pct = '';
    } catch {
      error = `Could not set the rate for grade ${grade}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <ul data-testid="rates-list">
    {#each GRADES as g (g)}
      <li>
        Grade {g}: <span data-testid="rate-current-{g}">{rates[g] ?? 'n/a'}</span>
        {#if rates[g] !== undefined}
          <span data-testid="rate-row-{g}-start"><span data-testid="rate-pct">{rates[g]}</span>%</span>
        {/if}
      </li>
    {/each}
  </ul>

  <form data-testid="rate-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
