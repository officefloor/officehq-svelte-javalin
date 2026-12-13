<script lang="ts" module>
  /** A period on the sheet: a unique name and its from and to dates (YYYY-MM-DD), both inclusive. */
  export type Period = { id: number; name: string; from: string; to: string };

  /** The period whose dates contain a date, or null (periods never overlap, so at most one does). */
  export function periodOf(periods: Period[], date: string): Period | null {
    return periods.find((p) => p.from <= date && date <= p.to) ?? null;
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
    /** A period's due-total in cents: the due of the claims that count whose date falls in it. */
    dueTotal: (period: Period) => number;
    onsaved: (periods: Period[]) => void;
  } = $props();

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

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
      </li>
    {/each}
  </ul>
</section>
