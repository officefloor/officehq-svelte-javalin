<script lang="ts">
  import { session } from '../session.svelte';
  import { money, people, periodDueCents, type Period } from '../people.svelte';
  import { HttpError, postJson } from '../api/http';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (n === '' || /\s/.test(n)) {
      formError = 'Type a name for the period, as one word.';
      return;
    }
    if (f !== '' && !DATE.test(f)) {
      formError = 'Type the from-date as yyyy-mm-dd, or leave it blank for today.';
      return;
    }
    if (!DATE.test(t)) {
      formError = 'Type the to-date as yyyy-mm-dd.';
      return;
    }
    saving = true;
    try {
      people.periods = await postJson<Period[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods`, { name: n, from: f, to: t });
      name = '';
      from = '';
      to = '';
    } catch (e) {
      formError = e instanceof HttpError && e.status === 409
        ? 'That name is taken, or the dates overlap another period.'
        : e instanceof HttpError && e.status === 400
        ? 'The from-date must be on or before the to-date.'
        : 'The period could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>
  <table data-testid="periods-list">
    <thead><tr><th>Name</th><th>From</th><th>To</th><th>Due total</th></tr></thead>
    <tbody>
      {#each people.periods as p (p.name)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{money(periodDueCents(p))}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      From (yyyy-mm-dd)
      <input data-testid="period-form-from" placeholder={session.today} bind:value={from} oninput={() => (formError = '')} />
    </label>
    <label>
      To (yyyy-mm-dd)
      <input data-testid="period-form-to" bind:value={to} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if formError}<p data-testid="period-form-error">{formError}</p>{/if}
  </form>
</section>
