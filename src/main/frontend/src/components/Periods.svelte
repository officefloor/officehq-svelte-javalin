<script lang="ts">
  import { periods, addPeriod, periodDue } from '../state/periods.svelte';
  import { people } from '../state/people.svelte';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  const sorted = $derived([...periods.list].sort((a, b) => a.from.localeCompare(b.from)));

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (!n) {
      error = 'Type a name for the period.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      error = 'Type a from-date and a to-date (yyyy-mm-dd).';
      return;
    }
    if (t < f) {
      error = 'The to-date must be on or after the from-date.';
      return;
    }
    busy = true;
    try {
      await addPeriod(n, f, t);
      name = '';
      from = '';
      to = '';
    } catch {
      error = 'Could not add the period: its name is taken or it overlaps another period.';
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input type="date" data-testid="period-form-from" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="period-form-to" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit">Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>

  <table data-testid="period-list">
    <thead><tr><th>Period</th><th>From</th><th>To</th><th>Due-total</th></tr></thead>
    <tbody>
      {#each sorted as p (p.name)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{periodDue(p, people.list)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
