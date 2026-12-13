<script lang="ts" module>
  import { cents } from '../money';

  /**
   * A period on the sheet: a unique name and its from and to dates (YYYY-MM-DD), both inclusive;
   * whether it is closed, the due-total fixed when it was closed (null while open), and each
   * person's due-total fixed then, by person id (empty while open; a person added later has none).
   */
  export type Period = {
    id: number;
    name: string;
    from: string;
    to: string;
    closed: boolean;
    closedTotal: string | null;
    personTotals: Record<string, string>;
  };

  /** The period whose dates contain a date, or null (periods never overlap, so at most one does). */
  export function periodOf(periods: Period[], date: string): Period | null {
    return periods.find((p) => p.from <= date && date <= p.to) ?? null;
  }

  /**
   * A person's due-total for a period as shown, in cents: when the period is closed, the figure fixed
   * for them then (0 for a person added later); while it is open, their live figure.
   */
  export function personPeriodShownCents(period: Period, personId: number, live: () => number): number {
    if (!period.closed) return live();
    const fixed = period.personTotals?.[String(personId)];
    return fixed === undefined ? 0 : cents(fixed);
  }
</script>

<script lang="ts">
  import { HttpError, postJson } from '../api/http';
  import { formatCents } from '../money';

  let {
    sheet,
    periods,
    dueTotal,
    onsaved,
  }: {
    sheet: string;
    periods: Period[];
    /** A period's due-total as shown, in cents: the sum of the people's figures for it. */
    dueTotal: (period: Period) => number;
    onsaved: (periods: Period[]) => void;
  } = $props();

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  /** The error shown on a period's row after a refused action, by period id. */
  let rowErrors = $state<Record<number, string>>({});
  let closing = $state<number | null>(null);

  async function close(period: Period): Promise<void> {
    if (closing === period.id) return;
    delete rowErrors[period.id];
    closing = period.id;
    try {
      onsaved(await postJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods/${period.id}/close`, {}));
    } catch (err) {
      rowErrors[period.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not close a period.'
          : err instanceof HttpError && err.status === 409
          ? 'The period is already closed.'
          : 'The period could not be closed.';
    } finally {
      closing = null;
    }
  }

  async function reopen(period: Period): Promise<void> {
    if (closing === period.id) return;
    delete rowErrors[period.id];
    closing = period.id;
    try {
      onsaved(await postJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods/${period.id}/reopen`, {}));
    } catch (err) {
      rowErrors[period.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not reopen a period.'
          : err instanceof HttpError && err.status === 409
            ? 'The period is not closed.'
            : 'The period could not be reopened.';
    } finally {
      closing = null;
    }
  }

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (name.trim() === '') {
      error = 'A period needs a name.';
      return;
    }
    if (!DATE.test(from.trim()) || !DATE.test(to.trim())) {
      error = 'A from and a to date are YYYY-MM-DD.';
      return;
    }
    if (from.trim() > to.trim()) {
      error = 'A period’s from-date is on or before its to-date.';
      return;
    }
    saving = true;
    try {
      onsaved(await postJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods`, {
        name: name.trim(),
        from: from.trim(),
        to: to.trim(),
      }));
      name = '';
      from = '';
      to = '';
    } catch (err) {
      error =
        err instanceof HttpError && err.status === 409
          ? 'That name is in use, or the dates overlap another period.'
          : 'The period could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h3>Periods</h3>
  <form data-testid="period-form" onsubmit={submit}>
    <label>Name <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>From <input data-testid="period-form-from" placeholder="YYYY-MM-DD" bind:value={from} oninput={() => (error = '')} /></label>
    <label>To <input data-testid="period-form-to" placeholder="YYYY-MM-DD" bind:value={to} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="periods-list">
    {#each periods as p (p.id)}
      <li data-testid="period-row-{p.name}">
        <span data-testid="period-name">{p.name}</span>
        <span data-testid="period-from">{p.from}</span> to <span data-testid="period-to">{p.to}</span>
        Due <strong data-testid="period-due-total">{formatCents(dueTotal(p))}</strong>
        Closed <span data-testid="period-closed">{p.closed ? 'yes' : 'no'}</span>
        {#if !p.closed}
          <button type="button" data-testid="period-close" disabled={closing === p.id} onclick={() => close(p)}>Close</button>
        {/if}
        <button type="button" data-testid="period-reopen" disabled={closing === p.id} onclick={() => reopen(p)}>Reopen</button>
        {#if rowErrors[p.id]}<p data-testid="period-error" role="alert">{rowErrors[p.id]}</p>{/if}
      </li>
    {/each}
  </ul>
</section>
