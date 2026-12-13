<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { periods, addPeriod, generatePeriods, importOpenings, generateFiscalYear, rolloverYear, undoRollover, generateQuarters, closePeriod, softClosePeriod, reopenPeriod, setPeriodLocked, periodDueCents, periodClaimCount, type Period } from '../periods.svelte';
  import { showDue } from '../rates.svelte';
  import { fiscalYearOf } from '../settings.svelte';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // The last refused action on a period row: cleared when the next action on any row is taken.
  let rowError = $state<{ id: number; message: string } | null>(null);

  async function close(p: Period, soft = false): Promise<void> {
    rowError = null;
    try {
      await (soft ? softClosePeriod(p.id) : closePeriod(p.id));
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
            ? (p.locked ? 'The period is locked.' : 'The period is not closed.')
            : 'Could not reopen the period.',
      };
    }
  }

  async function setLocked(p: Period, locked: boolean): Promise<void> {
    rowError = null;
    try {
      await setPeriodLocked(p.id, locked);
    } catch (e) {
      rowError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 403
          ? `Only a steward can ${locked ? 'lock' : 'unlock'} a period.`
          : e instanceof HttpError && e.status === 409
            ? (locked ? 'The period is already locked.' : 'The period is not locked.')
            : `Could not ${locked ? 'lock' : 'unlock'} the period.`,
      };
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  // How many the last generate made: gone while a generate runs.
  let generated = $state<number | null>(null);
  let generating = false;

  async function generate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const f = genFrom.trim();
    const t = genTo.trim();
    if ((f && !DATE.test(f)) || (t && !DATE.test(t))) {
      genError = 'The from and to dates must be dates, yyyy-mm-dd.';
      return;
    }
    if (f && t && t < f) {
      genError = 'The to-date must be on or after the from-date.';
      return;
    }
    generating = true;
    try {
      generated = await generatePeriods(f, t);
    } catch (e) {
      genError = e instanceof HttpError && e.status === 400
        ? 'The to-date must be on or after the from-date.'
        : 'Could not generate the periods.';
    } finally {
      generating = false;
    }
  }

  let fyYear = $state('');

  // Shares the generated count and error with the monthly generator: both make monthly periods.
  async function generateFy(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const y = fyYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'The fiscal year must be a year, yyyy.';
      return;
    }
    generating = true;
    try {
      generated = await generateFiscalYear(y);
    } catch {
      genError = 'Could not generate the fiscal year.';
    } finally {
      generating = false;
    }
  }

  let rollYear = $state('');
  let rollError = $state('');
  // How many periods the last rollover made: gone while a rollover runs.
  let rolled = $state<number | null>(null);
  let rolling = false;

  async function rollover(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (rolling) return;
    rollError = '';
    rolled = null;
    const y = rollYear.trim();
    if (!/^\d{4}$/.test(y)) {
      rollError = 'The year must be a year, yyyy.';
      return;
    }
    rolling = true;
    try {
      rolled = await rolloverYear(y);
    } catch (e) {
      rollError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can roll the year over.'
        : e instanceof HttpError && e.status === 409
          ? `FY${y} has no periods.`
          : 'Could not roll the year over.';
    } finally {
      rolling = false;
    }
  }

  let undoing = false;

  async function undoLastRollover(): Promise<void> {
    if (undoing) return;
    rollError = '';
    undoing = true;
    try {
      await undoRollover();
    } catch (e) {
      const title = e instanceof HttpError && e.body && typeof e.body === 'object' && 'title' in e.body
        ? String((e.body as { title: unknown }).title)
        : '';
      rollError = title || 'Could not undo the rollover.';
    } finally {
      undoing = false;
    }
  }

  let quartersYear = $state('');

  // Shares the generated count and error with the other generators.
  async function generateQuartersOf(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const y = quartersYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'The year must be a year, yyyy.';
      return;
    }
    generating = true;
    try {
      generated = await generateQuarters(y);
    } catch {
      genError = 'Could not generate the quarters.';
    } finally {
      generating = false;
    }
  }

  let openingText = $state('');
  let openingError = $state('');
  // How many lines the last paste put through: gone while a paste runs.
  let openingDone = $state<number | null>(null);
  let openingRunning = false;

  /** The paste box changed: its old result and error no longer apply. */
  function openingChanged(): void {
    openingError = '';
    openingDone = null;
  }

  async function runOpenings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (openingRunning) return;
    openingChanged();
    if (openingText.trim() === '') {
      openingError = 'Paste at least one line of name,period,amount.';
      return;
    }
    openingRunning = true;
    try {
      openingDone = await importOpenings(openingText);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      openingError = message ? `No opening balance was set: ${message}.` : 'No opening balance was set.';
    } finally {
      openingRunning = false;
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
    const c = cap.trim();
    if (c && (!/^\d{1,6}$/.test(c) || Number(c) < 1)) {
      formError = 'The cap must be a whole number of at least 1, or blank for none.';
      return;
    }
    submitting = true;
    try {
      await addPeriod(n, f, t, c);
      name = '';
      from = '';
      to = '';
      cap = '';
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
    <label>Claim cap <input data-testid="period-form-cap" inputmode="numeric" placeholder="none" bind:value={cap} /></label>
    <button type="submit" data-testid="period-form-submit">Add period</button>
    {#if formError}<p data-testid="period-form-error" role="alert">{formError}</p>{/if}
  </form>

  <form data-testid="period-generate-form" onsubmit={generate} oninput={() => (genError = '')}>
    <label>From <input data-testid="period-generate-from" placeholder="yyyy-mm-dd" bind:value={genFrom} /></label>
    <label>To <input data-testid="period-generate-to" placeholder="yyyy-mm-dd" bind:value={genTo} /></label>
    <button type="submit" data-testid="period-generate">Generate monthly periods</button>
    {#if generated !== null}<span>Made: <strong data-testid="period-generated">{generated}</strong></span>{/if}
    {#if genError}<p data-testid="period-generate-error" role="alert">{genError}</p>{/if}
  </form>

  <form data-testid="period-generate-fy-form" onsubmit={generateFy} oninput={() => (genError = '')}>
    <label>Fiscal year <input data-testid="period-generate-fy-year" placeholder="yyyy" bind:value={fyYear} /></label>
    <button type="submit" data-testid="period-generate-fy">Generate fiscal year</button>
  </form>

  <form data-testid="rollover-form" onsubmit={rollover} oninput={() => (rollError = '')}>
    <label>Roll over fiscal year <input data-testid="rollover-year" placeholder="yyyy" bind:value={rollYear} /></label>
    <button type="submit" data-testid="rollover">Roll the year over</button>
    <button type="button" data-testid="rollover-undo" onclick={undoLastRollover}>Undo the last rollover</button>
    {#if rolled !== null}<span>Periods made: <strong data-testid="rollover-made">{rolled}</strong></span>{/if}
    {#if rollError}<p data-testid="rollover-error" role="alert">{rollError}</p>{/if}
  </form>

  <form data-testid="period-generate-quarters-form" onsubmit={generateQuartersOf} oninput={() => (genError = '')}>
    <label>Year <input data-testid="period-generate-quarters-year" placeholder="yyyy" bind:value={quartersYear} /></label>
    <button type="submit" data-testid="period-generate-quarters">Generate quarters</button>
  </form>

  <form data-testid="opening-import-form" onsubmit={runOpenings} oninput={openingChanged}>
    <label>Paste opening balances, one per line: name,period,amount
      <textarea data-testid="opening-import" rows="4" bind:value={openingText}></textarea>
    </label>
    <button type="submit" data-testid="opening-import-submit">Import opening balances</button>
    {#if openingDone !== null}<span>Lines: <strong data-testid="opening-import-done">{openingDone}</strong></span>{/if}
    {#if openingError}<p data-testid="opening-error" role="alert">{openingError}</p>{/if}
  </form>

  <table data-testid="periods-list">
    <thead><tr><th>Name</th><th>From</th><th>To</th><th>Due total</th><th>Closed</th><th>Fiscal year</th><th>Claim cap</th><th>Locked</th><th>Claims</th><th></th></tr></thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{fig(showDue(periodDueCents(p)))}</td>
          <td data-testid="period-closed">{p.closed ? 'yes' : p.soft ? 'soft' : 'no'}</td>
          <td data-testid="period-fy">{fiscalYearOf(p.from)}</td>
          <td data-testid="period-cap">{fig(p.cap ?? '')}</td>
          <td data-testid="period-locked">{p.locked ? 'yes' : 'no'}</td>
          <td data-testid="period-claims-count">{periodClaimCount(p)}</td>
          <td>
            {#if !p.closed}
              <button type="button" data-testid="period-close" onclick={() => close(p)}>Close</button>
            {/if}
            <button type="button" data-testid="period-soft-close" onclick={() => close(p, true)}>Soft close</button>
            <button type="button" data-testid="period-reopen" onclick={() => reopen(p)}>Reopen</button>
            <button type="button" data-testid="period-lock" onclick={() => setLocked(p, true)}>Lock</button>
            <button type="button" data-testid="period-unlock" onclick={() => setLocked(p, false)}>Unlock</button>
            {#if rowError?.id === p.id}<p data-testid="period-error" role="alert">{rowError.message}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
