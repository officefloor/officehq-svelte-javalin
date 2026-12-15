<script lang="ts">
  import { periods, addPeriod, periodDueCents } from '../periods.svelte';
  import { money } from '../claims.svelte';
  import { DATE } from '../rates.svelte';

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (n === '') {
      error = 'Type a name for the period.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      error = 'Type a from and a to date as YYYY-MM-DD.';
      return;
    }
    if (f > t) {
      error = 'The from-date must be on or before the to-date.';
      return;
    }
    const key = n.toLowerCase();
    if (periods.list.some((p) => p.name.toLowerCase() === key)) {
      error = 'A period with that name is already on the sheet.';
      return;
    }
    if (periods.list.some((p) => p.from <= t && f <= p.to)) {
      error = 'The dates overlap another period.';
      return;
    }
    submitting = true;
    try {
      await addPeriod(n, f, t);
      name = '';
      from = '';
      to = '';
    } catch {
      error = 'The period could not be added.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>
  <form data-testid="period-form" onsubmit={submit}>
    <label>Name <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>From <input type="date" data-testid="period-form-from" bind:value={from} oninput={() => (error = '')} /></label>
    <label>To <input type="date" data-testid="period-form-to" bind:value={to} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="period-form-submit">Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>

  <table data-testid="periods-list">
    <thead><tr><th>Name</th><th>From</th><th>To</th><th>Due-total</th></tr></thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{money(periodDueCents(p))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
