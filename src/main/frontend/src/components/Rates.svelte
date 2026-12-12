<script lang="ts">
  import { session } from '../session.svelte';
  import { GRADES, type Grade } from '../people.svelte';
  import { rateOf, ratesOf, setRate, PCT, NA } from '../rates.svelte';

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const value = pct.trim();
    if (!PCT.test(value)) {
      formError = 'The rate must be a percent, 0.00 or more, with up to two decimals.';
      return;
    }
    const fromValue = from.trim();
    if (fromValue && !/^\d{4}-\d{2}-\d{2}$/.test(fromValue)) {
      formError = 'The from-date must be a date, yyyy-mm-dd.';
      return;
    }
    const toValue = to.trim();
    if (toValue && !/^\d{4}-\d{2}-\d{2}$/.test(toValue)) {
      formError = 'The to-date must be a date, yyyy-mm-dd.';
      return;
    }
    if (fromValue && toValue && toValue < fromValue) {
      formError = 'The to-date must not be before the from-date.';
      return;
    }
    submitting = true;
    try {
      await setRate(grade, value, fromValue, toValue);
      pct = '';
      from = '';
      to = '';
    } catch {
      formError = 'Could not set the rate.';
    } finally {
      submitting = false;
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
    <label>From <input data-testid="rate-form-from" type="date" bind:value={from} /></label>
    <label>To <input data-testid="rate-form-to" type="date" bind:value={to} /></label>
    <button type="submit" data-testid="rate-form-submit">Set rate</button>
    {#if formError}<p data-testid="rate-form-error" role="alert">{formError}</p>{/if}
  </form>

  <table data-testid="rates-list">
    <thead><tr><th>Grade</th><th>From</th><th>To</th><th>Rate %</th></tr></thead>
    <tbody>
      {#each GRADES as g (g)}
        {#each ratesOf(g) as r (r.from ?? 'start')}
          <tr data-testid="rate-row-{g}-{r.from ?? 'start'}">
            <td data-testid="rate-grade">{g}</td>
            <td data-testid="rate-from">{r.from ?? 'start'}</td>
            <td data-testid="rate-to">{r.to ?? ''}</td>
            <td data-testid="rate-pct">{r.pct}</td>
          </tr>
        {/each}
      {/each}
    </tbody>
  </table>

  <p>In force on {session.today}:
    {#each GRADES as g (g)}
      <span>Grade {g}: <strong data-testid="rate-current-{g}">{rateOf(g) ?? NA}</strong></span>{' '}
    {/each}
  </p>
</section>
