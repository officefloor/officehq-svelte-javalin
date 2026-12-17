<script lang="ts" module>
  // A period of the sheet: its dates (yyyy-mm-dd) are both inclusive.
  export type Period = { id: number; name: string; from: string; to: string };

  /** The period whose dates contain `date`, if any (periods never overlap). */
  export function periodOf(periods: Period[], date: string): Period | undefined {
    return periods.find((p) => p.from <= date && date <= p.to);
  }
</script>

<script lang="ts">
  import { HttpError, postJson } from '../api/http';
  import { formatCents } from '../money';

  // The sheet's periods, each with its due-total, and the form that adds one. `onadded` hands a
  // period the server stored back to the owner of the periods.
  let {
    sheetId,
    periods,
    dueByPeriod,
    onadded,
  }: {
    sheetId: string;
    periods: Period[];
    dueByPeriod: Map<number, number>; // cents, by period id
    onadded: (period: Period) => void;
  } = $props();

  let formName = $state('');
  let formFrom = $state('');
  let formTo = $state('');
  let formError = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/periods`);
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const name = formName.trim();
    const from = formFrom.trim();
    const to = formTo.trim();
    if (!name) {
      formError = 'Type a name.';
      return;
    }
    if (periods.some((p) => p.name.toLowerCase() === name.toLowerCase())) {
      formError = 'That name is already in use on this sheet.';
      return;
    }
    if ((from && !DATE.test(from)) || !DATE.test(to)) {
      formError = 'Type the dates as yyyy-mm-dd.';
      return;
    }
    if (from && to < from) {
      formError = 'The to-date must be on or after the from-date.';
      return;
    }
    if (from && periods.some((p) => p.from <= to && from <= p.to)) {
      formError = 'The period overlaps another.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const added = await postJson<Period>(path, { name, from, to });
      if (path === base) {
        onadded(added);
        formName = '';
        formFrom = '';
        formTo = '';
      }
    } catch (e) {
      if (path === base)
        formError =
          e instanceof HttpError && e.status === 409
            ? 'The name is in use or the period overlaps another.'
            : 'The period could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={formName} oninput={() => (formError = '')} />
    </label>
    <label>
      From
      <input data-testid="period-form-from" placeholder="yyyy-mm-dd (empty: today)" bind:value={formFrom} oninput={() => (formError = '')} />
    </label>
    <label>
      To
      <input data-testid="period-form-to" placeholder="yyyy-mm-dd" bind:value={formTo} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if formError}<p data-testid="period-form-error">{formError}</p>{/if}
  </form>

  <table data-testid="periods-list">
    <thead>
      <tr><th>Name</th><th>From</th><th>To</th><th>Due</th></tr>
    </thead>
    <tbody>
      {#each periods as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{formatCents(dueByPeriod.get(p.id) ?? 0)}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
