<script lang="ts">
  import { HttpError } from '../api/http';
  import { addPeriod, type Period } from '../api/periods';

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
      <tr><th>Name</th><th>From</th><th>To</th><th>Due</th></tr>
    </thead>
    <tbody>
      {#each sorted as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{dueTotal(p)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
