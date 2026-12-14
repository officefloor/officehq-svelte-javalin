<script lang="ts" module>
  import { cents, figure } from '../money';

  /**
   * A period on the sheet: a unique name and its from and to dates (YYYY-MM-DD), both inclusive;
   * whether it is closed, the due-total fixed when it was closed (null while open), and each
   * person's due-total fixed then, by person id (empty while open; a person added later has none).
   * A soft-closed period is closed with `soft`: its figures are fixed, but its claims stay changeable.
   */
  export type Period = {
    id: number;
    name: string;
    from: string;
    to: string;
    closed: boolean;
    closedTotal: string | null;
    personTotals: Record<string, string>;
    /** Each person's carried figure fixed when it was closed, by person id (empty while open). */
    personCarried: Record<string, string>;
    /** Each person's opening balances for it summed, by person id: they add to the live carried figure. */
    openings?: Record<string, string>;
    soft: boolean;
    /** The most OPEN or PENDING claims each person may have in the period; null for no cap. */
    cap: number | null;
    /** A locked period cannot be reopened until a steward unlocks it. */
    locked: boolean;
  };

  /** The period whose dates contain a date, or null (periods never overlap, so at most one does). */
  export function periodOf(periods: Period[], date: string): Period | null {
    return periods.find((p) => p.from <= date && date <= p.to) ?? null;
  }

  /**
   * The fiscal year a date (YYYY-MM-DD) falls in, named FY<yyyy> by the calendar year its first day
   * falls in: a fiscal year starts on the first of the start month (1 to 12).
   */
  export function fiscalYearOf(date: string, startMonth: number): string {
    const year = Number(date.slice(0, 4));
    const month = Number(date.slice(5, 7));
    return `FY${month >= startMonth ? year : year - 1}`;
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

  /**
   * A person's carried figure for a period as shown, in cents: when the period is closed, the figure
   * fixed for them then (0 for a person added later); while it is open, their live figure.
   */
  export function personCarriedShownCents(period: Period, personId: number, live: () => number): number {
    if (!period.closed) return live();
    const fixed = period.personCarried?.[String(personId)];
    return fixed === undefined ? 0 : cents(fixed);
  }
</script>

<script lang="ts">
  import { HttpError, postJson } from '../api/http';
  import { formatCents } from '../money';

  let {
    sheet,
    periods,
    fiscalStartMonth,
    dueTotal,
    claimsCount,
    onsaved,
  }: {
    sheet: string;
    periods: Period[];
    /** The sheet's fiscal year start month (1 to 12). */
    fiscalStartMonth: number;
    /** A period's due-total as shown, in cents: the sum of the people's figures for it. */
    dueTotal: (period: Period) => number;
    /** How many claims belong to a period, VOID and DELETED claims left out. */
    claimsCount: (period: Period) => number;
    onsaved: (periods: Period[]) => void;
  } = $props();

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let error = $state('');
  let saving = $state(false);

  /** The error shown on a period's row after a refused action, by period id. */
  let rowErrors = $state<Record<number, string>>({});
  let closing = $state<number | null>(null);

  /** Close a period (`close`), or soft-close it (`soft-close`), fixing its figures now. */
  async function close(period: Period, action: 'close' | 'soft-close' = 'close'): Promise<void> {
    if (closing === period.id) return;
    delete rowErrors[period.id];
    closing = period.id;
    try {
      onsaved(await postJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods/${period.id}/${action}`, {}));
    } catch (err) {
      rowErrors[period.id] =
        err instanceof HttpError && err.status === 403
          ? 'Your role may not close a period.'
          : err instanceof HttpError && err.status === 409
          ? (period.soft ? 'The period is already soft-closed.' : 'The period is already closed.')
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
          : err instanceof HttpError && err.status === 423
            ? 'The period is locked; unlock it first.'
          : err instanceof HttpError && err.status === 409
            ? 'The period is not closed.'
            : 'The period could not be reopened.';
    } finally {
      closing = null;
    }
  }

  /** Lock or unlock a period; only a steward may. */
  async function setLocked(period: Period, action: 'lock' | 'unlock'): Promise<void> {
    if (closing === period.id) return;
    delete rowErrors[period.id];
    closing = period.id;
    try {
      onsaved(await postJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods/${period.id}/${action}`, {}));
    } catch (err) {
      rowErrors[period.id] =
        err instanceof HttpError && err.status === 403
          ? `Only a steward may ${action} a period.`
          : err instanceof HttpError && err.status === 409
            ? (action === 'lock' ? 'The period is already locked.' : 'The period is not locked.')
            : `The period could not be ${action}ed.`;
    } finally {
      closing = null;
    }
  }

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let openingText = $state('');
  let openingError = $state('');
  /** How many lines the last opening-balance paste set; null while one runs or before any. */
  let openingsDone = $state<number | null>(null);
  let openingImporting = $state(false);

  /** Paste opening balances as lines of name,period,amount: all are checked first, any error refuses all. */
  async function importOpenings(): Promise<void> {
    if (openingImporting) return;
    openingError = '';
    openingsDone = null;
    openingImporting = true;
    try {
      const result = await postJson<{ set: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/openings/import`,
        { text: openingText },
      );
      onsaved(result.periods);
      openingsDone = result.set;
    } catch (err) {
      const title = err instanceof HttpError ? (err.body as { title?: unknown } | null)?.title : undefined;
      openingError = typeof title === 'string' && title ? title : 'The opening balances could not be imported; none were set.';
    } finally {
      openingImporting = false;
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  /** How many periods the last generate made; null while one runs or before any. */
  let generated = $state<number | null>(null);
  let generating = $state(false);

  async function generate(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = null;
    const f = genFrom.trim();
    const t = genTo.trim();
    if ((f !== '' && !DATE.test(f)) || (t !== '' && !DATE.test(t))) {
      genError = 'A from and a to date are YYYY-MM-DD.';
      return;
    }
    if (f !== '' && t !== '' && t < f) {
      genError = 'The to-date is before the from-date.';
      return;
    }
    generating = true;
    try {
      const result = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/periods/generate`,
        { from: f, to: t },
      );
      onsaved(result.periods);
      generated = result.made;
    } catch (err) {
      genError =
        err instanceof HttpError && err.status === 400
          ? 'The to-date is before the from-date.'
          : 'The periods could not be generated.';
    } finally {
      generating = false;
    }
  }


  let fyYear = $state('');

  /** Generate the twelve monthly periods of a fiscal year, as the period generator does. */
  async function generateFy(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = null;
    const y = fyYear.trim();
    if (y !== '' && !/^\d{4}$/.test(y)) {
      genError = 'A fiscal year is a four-digit year (YYYY).';
      return;
    }
    generating = true;
    try {
      const result = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/periods/generate-fy`,
        { year: y },
      );
      onsaved(result.periods);
      generated = result.made;
    } catch (err) {
      genError =
        err instanceof HttpError && err.status === 400
          ? 'A fiscal year is a four-digit year (YYYY).'
          : 'The periods could not be generated.';
    } finally {
      generating = false;
    }
  }

  let rolloverYear = $state('');
  let rolloverError = $state('');
  /** How many periods the last rollover made; null while one runs or before any. */
  let rolloverMade = $state<number | null>(null);
  let rollingOver = $state(false);

  /**
   * Roll a fiscal year over (a steward only): generate the next fiscal year's periods and carry each
   * person's open figure at the old year's end into the new year's first period.
   */
  async function rollover(): Promise<void> {
    if (rollingOver) return;
    rolloverError = '';
    rolloverMade = null;
    const y = rolloverYear.trim();
    if (!/^\d{4}$/.test(y)) {
      rolloverError = 'A fiscal year is a four-digit year (YYYY).';
      return;
    }
    rollingOver = true;
    try {
      const result = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/periods/rollover`,
        { year: y },
      );
      onsaved(result.periods);
      rolloverMade = result.made;
    } catch (err) {
      const title = err instanceof HttpError ? (err.body as { title?: unknown } | null)?.title : undefined;
      rolloverError = typeof title === 'string' && title ? title : 'The year could not be rolled over.';
    } finally {
      rollingOver = false;
    }
  }

  /** Undo the last rollover (only by the steward who made it, on the sheet-today it was made). */
  async function rolloverUndo(): Promise<void> {
    if (rollingOver) return;
    rolloverError = '';
    rolloverMade = null;
    rollingOver = true;
    try {
      const result = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/periods/rollover/undo`,
        {},
      );
      onsaved(result.periods);
    } catch (err) {
      const title = err instanceof HttpError ? (err.body as { title?: unknown } | null)?.title : undefined;
      rolloverError = typeof title === 'string' && title ? title : 'The rollover could not be undone.';
    } finally {
      rollingOver = false;
    }
  }

  let quarterYear = $state('');

  /** Generate the four calendar quarters of a year (yyyy-Q1 to yyyy-Q4), as the period form adds them. */
  async function generateQuarters(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = null;
    const y = quarterYear.trim();
    if (y !== '' && !/^\d{4}$/.test(y)) {
      genError = 'A year is a four-digit year (YYYY).';
      return;
    }
    generating = true;
    try {
      const result = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(sheet)}/periods/generate-quarters`,
        { year: y },
      );
      onsaved(result.periods);
      generated = result.made;
    } catch (err) {
      genError =
        err instanceof HttpError && err.status === 400
          ? 'A year is a four-digit year (YYYY).'
          : 'The quarters could not be generated.';
    } finally {
      generating = false;
    }
  }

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
    if (cap.trim() !== '' && (!/^\d+$/.test(cap.trim()) || Number(cap.trim()) < 1)) {
      error = 'A claim cap is a whole number of at least 1, or blank for none.';
      return;
    }
    saving = true;
    try {
      onsaved(await postJson<Period[]>(`/api/sheets/${encodeURIComponent(sheet)}/periods`, {
        name: name.trim(),
        from: from.trim(),
        to: to.trim(),
        cap: cap.trim(),
      }));
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch (err) {
      error =
        err instanceof HttpError && err.status === 409
          ? 'That name is in use, or the dates overlap another period.'
          : err instanceof HttpError && err.status === 400
          ? 'A claim cap is a whole number of at least 1, or blank for none.'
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
    <label>Claim cap <input data-testid="period-form-cap" inputmode="numeric" placeholder="none" bind:value={cap} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>
  <div data-testid="period-generate-form">
    <label>From <input data-testid="period-generate-from" placeholder="YYYY-MM-DD" bind:value={genFrom} oninput={() => (genError = '')} /></label>
    <label>To <input data-testid="period-generate-to" placeholder="YYYY-MM-DD" bind:value={genTo} oninput={() => (genError = '')} /></label>
    <button type="button" data-testid="period-generate" disabled={generating} onclick={generate}>Generate monthly periods</button>
    <label>Fiscal year <input data-testid="period-generate-fy-year" placeholder="YYYY" bind:value={fyYear} oninput={() => (genError = '')} /></label>
    <button type="button" data-testid="period-generate-fy" disabled={generating} onclick={generateFy}>Generate fiscal year</button>
    <label>Year <input data-testid="period-generate-quarters-year" placeholder="YYYY" bind:value={quarterYear} oninput={() => (genError = '')} /></label>
    <button type="button" data-testid="period-generate-quarters" disabled={generating} onclick={generateQuarters}>Generate quarters</button>
    {#if generated !== null}Made <span data-testid="period-generated">{generated}</span>{/if}
    {#if genError}<p data-testid="period-generate-error" role="alert">{genError}</p>{/if}
  </div>
  <div data-testid="rollover-form">
    <label>Roll over fiscal year <input data-testid="rollover-year" placeholder="YYYY" bind:value={rolloverYear} oninput={() => (rolloverError = '')} /></label>
    <button type="button" data-testid="rollover" disabled={rollingOver} onclick={rollover}>Roll the year over</button>
    <button type="button" data-testid="rollover-undo" disabled={rollingOver} onclick={rolloverUndo}>Undo the last rollover</button>
    {#if rolloverMade !== null}Made <span data-testid="rollover-made">{rolloverMade}</span>{/if}
    {#if rolloverError}<p data-testid="rollover-error" role="alert">{rolloverError}</p>{/if}
  </div>
  <div data-testid="opening-import-panel">
    <label>
      Opening balances (name,period,amount per line)
      <textarea data-testid="opening-import" rows="4" bind:value={openingText} oninput={() => (openingError = '')}></textarea>
    </label>
    <button type="button" data-testid="opening-import-submit" disabled={openingImporting} onclick={importOpenings}>Import opening balances</button>
    {#if openingsDone !== null}<p>Set: <span data-testid="opening-import-done">{openingsDone}</span></p>{/if}
    {#if openingError}<p data-testid="opening-error" role="alert">{openingError}</p>{/if}
  </div>
  <ul data-testid="periods-list">
    {#each periods as p (p.id)}
      <li data-testid="period-row-{p.name}">
        <span data-testid="period-name">{p.name}</span>
        <span data-testid="period-from">{p.from}</span> to <span data-testid="period-to">{p.to}</span>
        <span data-testid="period-fy">{fiscalYearOf(p.from, fiscalStartMonth)}</span>
        Due <strong data-testid="period-due-total">{figure(formatCents(dueTotal(p)))}</strong>
        Claims <span data-testid="period-claims-count">{claimsCount(p)}</span>
        Cap <span data-testid="period-cap">{figure(p.cap ?? '')}</span>
        Closed <span data-testid="period-closed">{p.closed ? (p.soft ? 'soft' : 'yes') : 'no'}</span>
        {#if !p.closed || p.soft}
          <button type="button" data-testid="period-close" disabled={closing === p.id} onclick={() => close(p)}>Close</button>
        {/if}
        <button type="button" data-testid="period-soft-close" disabled={closing === p.id} onclick={() => close(p, 'soft-close')}>Soft close</button>
        <button type="button" data-testid="period-reopen" disabled={closing === p.id} onclick={() => reopen(p)}>Reopen</button>
        Locked <span data-testid="period-locked">{p.locked ? 'yes' : 'no'}</span>
        <button type="button" data-testid="period-lock" disabled={closing === p.id} onclick={() => setLocked(p, 'lock')}>Lock</button>
        <button type="button" data-testid="period-unlock" disabled={closing === p.id} onclick={() => setLocked(p, 'unlock')}>Unlock</button>
        {#if rowErrors[p.id]}<p data-testid="period-error" role="alert">{rowErrors[p.id]}</p>{/if}
      </li>
    {/each}
  </ul>
</section>
