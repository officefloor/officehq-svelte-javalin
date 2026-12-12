<script lang="ts">
  import { rates, setRate, rateOf, PCT, NA } from '../state/rates.svelte';
  import { GRADES, type Grade } from '../state/people.svelte';

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  // By grade, then from-date, the rate from the start first.
  const sorted = $derived(
    [...rates.list].sort(
      (a, b) => a.grade.localeCompare(b.grade) || (a.from ?? '').localeCompare(b.from ?? ''),
    ),
  );

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const p = pct.trim();
    if (!PCT.test(p)) {
      error = 'Type a rate: a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const f = from.trim();
    if (f && !/^\d{4}-\d{2}-\d{2}$/.test(f)) {
      error = 'Type a from-date (yyyy-mm-dd), or leave it blank for a rate from the start.';
      return;
    }
    const t = to.trim();
    if (t && !/^\d{4}-\d{2}-\d{2}$/.test(t)) {
      error = 'Type a to-date (yyyy-mm-dd), or leave it blank for a rate with no end.';
      return;
    }
    if (t && f && t < f) {
      error = 'The to-date cannot be before the from-date.';
      return;
    }
    busy = true;
    try {
      await setRate(grade, p, f, t);
      pct = '';
      from = '';
      to = '';
    } catch {
      error = 'Could not set the rate.';
    } finally {
      busy = false;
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
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input type="date" data-testid="rate-form-from" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="rate-form-to" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit">Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>

  <p data-testid="rate-current">
    In force today:
    {#each GRADES as g (g)}
      <span>{g} <strong data-testid="rate-current-{g}">{rateOf(g) ?? NA}</strong></span>{' '}
    {/each}
  </p>

  <table data-testid="rate-list">
    <thead><tr><th>Grade</th><th>From</th><th>To</th><th>Rate (%)</th></tr></thead>
    <tbody>
      {#each sorted as r (`${r.grade}-${r.from ?? 'start'}`)}
        <tr data-testid="rate-row-{r.grade}-{r.from ?? 'start'}">
          <td data-testid="rate-grade">{r.grade}</td>
          <td data-testid="rate-from">{r.from ?? 'start'}</td>
          <td data-testid="rate-to">{r.to ?? ''}</td>
          <td data-testid="rate-pct">{r.pct}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
