<script lang="ts">
  import { HttpError } from '../api/http';
  import { cents, claims, counts, money } from '../claims.svelte';
  import { people } from '../people.svelte';
  import { addPeriod, closePeriod, reopenPeriod, periods, type Period } from '../periods.svelte';
  import { claimDueCents } from '../rates.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  let rowErrors = $state<Record<number, string>>({});
  let closing = $state<Record<number, boolean>>({});

  async function close(p: Period): Promise<void> {
    if (closing[p.id]) return;
    rowErrors[p.id] = '';
    closing[p.id] = true;
    try {
      await closePeriod(sheet, p.id);
    } catch (e) {
      rowErrors[p.id] = e instanceof HttpError && e.status === 409
        ? 'That period is already closed.'
        : 'Could not close that period.';
    } finally {
      closing[p.id] = false;
    }
  }

  async function reopen(p: Period): Promise<void> {
    if (closing[p.id]) return;
    rowErrors[p.id] = '';
    closing[p.id] = true;
    try {
      await reopenPeriod(sheet, p.id);
    } catch (e) {
      rowErrors[p.id] = e instanceof HttpError && e.status === 403
        ? 'Only a steward can reopen a period.'
        : e instanceof HttpError && e.status === 409
          ? 'That period is not closed.'
          : 'Could not reopen that period.';
    } finally {
      closing[p.id] = false;
    }
  }

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  /** A period's due-total: fixed when it was closed; while open, the figures of the claims that count whose date falls in it (n/a skipped). */
  function dueTotal(p: Period): number {
    if (p.closed && p.closedTotal !== null) return cents(p.closedTotal);
    const grades = new Map(people.list.map((x) => [x.id, x.grades]));
    let sum = 0;
    for (const c of claims.list) {
      const personGrades = grades.get(c.personId);
      if (!counts(c) || personGrades === undefined || c.date < p.from || c.date > p.to) continue;
      sum += claimDueCents(c, personGrades) ?? 0;
    }
    return sum;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing
    error = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (n === '') {
      error = 'A period needs a name.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      error = 'A period runs from a date to a date, yyyy-mm-dd.';
      return;
    }
    if (f > t) {
      error = 'A period\'s from-date is on or before its to-date.';
      return;
    }
    saving = true;
    try {
      await addPeriod(sheet, n, f, t);
      name = '';
      from = '';
      to = '';
    } catch (e) {
      error = e instanceof HttpError && e.status === 409
        ? 'That name is already in use, or those dates overlap another period.'
        : 'Could not add that period.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h3>Periods</h3>
  <table data-testid="periods-list">
    <thead>
      <tr><th>Name</th><th>From</th><th>To</th><th>Due total</th><th>Closed</th><th></th></tr>
    </thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{money(dueTotal(p))}</td>
          <td data-testid="period-closed">{p.closed ? 'yes' : 'no'}</td>
          <td>
            {#if !p.closed}
              <button type="button" data-testid="period-close" disabled={closing[p.id]} onclick={() => close(p)}>
                Close
              </button>
            {/if}
            <button type="button" data-testid="period-reopen" disabled={closing[p.id]} onclick={() => reopen(p)}>
              Reopen
            </button>
            {#if rowErrors[p.id]}<p data-testid="period-error" role="alert">{rowErrors[p.id]}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input data-testid="period-form-from" type="date" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input data-testid="period-form-to" type="date" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
