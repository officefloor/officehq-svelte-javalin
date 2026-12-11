<script lang="ts">
  import { HttpError } from '../api/http';
  import { addPeriod, closePeriod, reopenPeriod, type Period } from '../api/periods';

  // The sheet's periods, each with its due-total, and the form that adds one. Every period the
  // store returns goes to `onsaved`, which keeps the sheet's periods.
  let {
    sheetId,
    periods,
    dueTotal,
    onsaved,
  }: {
    sheetId: string;
    periods: Period[];
    /** The period's due-total as the screen shows it. */
    dueTotal: (period: Period) => string;
    onsaved: (period: Period) => void;
  } = $props();

  const sorted = $derived([...periods].sort((a, b) => a.from.localeCompare(b.from)));

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let formError = $state('');
  let saving = $state(false);

  // The error of the last action refused on each period's row, by period id.
  let periodErrors = $state<Record<number, string>>({});
  let closing = $state<number | null>(null);

  async function close(period: Period): Promise<void> {
    if (closing === period.id) return; // a second press before the first has answered
    delete periodErrors[period.id];
    if (period.closed) {
      periodErrors[period.id] = `Period ${period.name} is already closed.`;
      return;
    }
    closing = period.id;
    try {
      onsaved(await closePeriod(sheetId, period.id));
    } catch (e) {
      periodErrors[period.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not close a period on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? `Period ${period.name} is already closed.`
          : 'Could not close this period.';
    } finally {
      closing = null;
    }
  }

  async function reopen(period: Period): Promise<void> {
    if (closing === period.id) return; // a second press before the first has answered
    delete periodErrors[period.id];
    if (!period.closed) {
      periodErrors[period.id] = `Period ${period.name} is not closed.`;
      return;
    }
    closing = period.id;
    try {
      onsaved(await reopenPeriod(sheetId, period.id));
    } catch (e) {
      periodErrors[period.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not reopen a period on this sheet.'
          : e instanceof HttpError && e.status === 409
            ? `Period ${period.name} is not closed.`
            : 'Could not reopen this period.';
    } finally {
      closing = null;
    }
  }

  function overlapping(f: string, t: string): Period | undefined {
    return periods.find((p) => p.from <= t && f <= p.to);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (n === '') {
      formError = 'A period needs a name.';
      return;
    }
    if ((f !== '' && !DATE.test(f)) || !DATE.test(t)) {
      formError = 'Type the dates as YYYY-MM-DD (a blank from-date is the sheet\'s today).';
      return;
    }
    if (f !== '' && f > t) {
      formError = 'A period\'s from-date is on or before its to-date.';
      return;
    }
    if (periods.some((p) => p.name.toLowerCase() === n.toLowerCase())) {
      formError = 'That name is already in use on this sheet.';
      return;
    }
    const clash = f === '' ? undefined : overlapping(f, t);
    if (clash) {
      formError = `That period overlaps period ${clash.name}.`;
      return;
    }
    saving = true;
    try {
      onsaved(await addPeriod(sheetId, { name: n, from: f, to: t }));
      name = '';
      from = '';
      to = '';
    } catch (e) {
      formError =
        e instanceof HttpError && e.status === 409
          ? 'That name is in use, or the period overlaps another one on this sheet.'
          : 'Could not add this period.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h3>Periods</h3>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      From
      <input type="date" data-testid="period-form-from" bind:value={from} oninput={() => (formError = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="period-form-to" bind:value={to} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if formError}
      <p role="alert" data-testid="period-form-error">{formError}</p>
    {/if}
  </form>

  <table data-testid="period-list">
    <thead>
      <tr><th>Name</th><th>From</th><th>To</th><th>Due</th><th>Closed</th></tr>
    </thead>
    <tbody>
      {#each sorted as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{dueTotal(p)}</td>
          <td>
            <span data-testid="period-closed">{p.closed ? 'yes' : 'no'}</span>
            <button type="button" data-testid="period-close" disabled={closing === p.id}
              onclick={() => close(p)}>Close</button>
            <button type="button" data-testid="period-reopen" disabled={closing === p.id}
              onclick={() => reopen(p)}>Reopen</button>
            {#if periodErrors[p.id]}
              <p role="alert" data-testid="period-error">{periodErrors[p.id]}</p>
            {/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
