<script lang="ts">
  import { HttpError } from '../api/http';
  import { periods, addPeriod, closePeriod, reopenPeriod, periodDueCents, type Period } from '../periods.svelte';
  import { showDue } from '../rates.svelte';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // The last refused action on a period row: cleared when the next action on any row is taken.
  let rowError = $state<{ id: number; message: string } | null>(null);

  async function close(p: Period): Promise<void> {
    rowError = null;
    try {
      await closePeriod(p.id);
    } catch (e) {
      rowError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 409
          ? 'The period is already closed.'
          : e instanceof HttpError && e.status === 403
          ? 'Your role may not close a period.'
          : 'Could not close the period.',
      };
    }
  }

  async function reopen(p: Period): Promise<void> {
    rowError = null;
    try {
      await reopenPeriod(p.id);
    } catch (e) {
      rowError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Your role may not reopen a period.'
          : e instanceof HttpError && e.status === 409
            ? 'The period is not closed.'
            : 'Could not reopen the period.',
      };
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (!n) {
      formError = 'A name is required.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      formError = 'The from and to dates must be dates, yyyy-mm-dd.';
      return;
    }
    if (f > t) {
      formError = 'The from-date must be on or before the to-date.';
      return;
    }
    submitting = true;
    try {
      await addPeriod(n, f, t);
      name = '';
      from = '';
      to = '';
    } catch (e) {
      if (e instanceof HttpError && e.status === 409) {
        formError = 'That name is in use, or the dates overlap another period.';
      } else {
        formError = 'Could not add the period.';
      }
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>
  <form data-testid="period-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Name <input data-testid="period-form-name" bind:value={name} /></label>
    <label>From <input data-testid="period-form-from" placeholder="yyyy-mm-dd" bind:value={from} /></label>
    <label>To <input data-testid="period-form-to" placeholder="yyyy-mm-dd" bind:value={to} /></label>
    <button type="submit" data-testid="period-form-submit">Add period</button>
    {#if formError}<p data-testid="period-form-error" role="alert">{formError}</p>{/if}
  </form>

  <table data-testid="periods-list">
    <thead><tr><th>Name</th><th>From</th><th>To</th><th>Due total</th><th>Closed</th><th></th></tr></thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{showDue(periodDueCents(p))}</td>
          <td data-testid="period-closed">{p.closed ? 'yes' : 'no'}</td>
          <td>
            {#if !p.closed}
              <button type="button" data-testid="period-close" onclick={() => close(p)}>Close</button>
            {/if}
            <button type="button" data-testid="period-reopen" onclick={() => reopen(p)}>Reopen</button>
            {#if rowError?.id === p.id}<p data-testid="period-error" role="alert">{rowError.message}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
