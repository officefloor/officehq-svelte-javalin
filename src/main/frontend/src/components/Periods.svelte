<script lang="ts">
  import { figure } from '../locale.svelte';
  import { periods, addPeriod, generatePeriods, generateFiscalYear, generateQuarters, closePeriod, softClosePeriod, reopenPeriod, setPeriodLocked, importOpenings, rolloverYear, undoRollover, periodDueCents, periodClaimCount, type Period } from '../periods.svelte';
  import { money } from '../claims.svelte';
  import { DATE } from '../rates.svelte';
  import { settings, fiscalYearOf } from '../settings.svelte';

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  // The period whose last action was refused, and why.
  let actionError = $state<{ id: number; message: string } | null>(null);

  async function close(p: Period): Promise<void> {
    actionError = null;
    if (p.closed) {
      actionError = { id: p.id, message: 'The period is already closed.' };
      return;
    }
    try {
      await closePeriod(p.id);
    } catch {
      actionError = { id: p.id, message: 'The period could not be closed: your role may not close a period.' };
    }
  }

  async function softClose(p: Period): Promise<void> {
    actionError = null;
    if (p.closed || p.soft) {
      actionError = { id: p.id, message: p.closed ? 'The period is already closed.' : 'The period is already soft-closed.' };
      return;
    }
    try {
      await softClosePeriod(p.id);
    } catch {
      actionError = { id: p.id, message: 'The period could not be soft-closed: your role may not close a period.' };
    }
  }

  async function reopen(p: Period): Promise<void> {
    actionError = null;
    if (!p.closed && !p.soft) {
      actionError = { id: p.id, message: 'The period is not closed.' };
      return;
    }
    if (p.locked) {
      actionError = { id: p.id, message: 'The period is locked: unlock it before reopening it.' };
      return;
    }
    try {
      await reopenPeriod(p.id);
    } catch {
      actionError = { id: p.id, message: 'The period could not be reopened: your role may not reopen a period.' };
    }
  }

  async function setLocked(p: Period, locked: boolean): Promise<void> {
    actionError = null;
    if (!!p.locked === locked) {
      actionError = { id: p.id, message: locked ? 'The period is already locked.' : 'The period is not locked.' };
      return;
    }
    try {
      await setPeriodLocked(p.id, locked);
    } catch {
      actionError = { id: p.id, message: `The period could not be ${locked ? 'locked' : 'unlocked'}: only a steward may ${locked ? 'lock' : 'unlock'} a period.` };
    }
  }

  // The month generator: its dates, its error, and how many periods its last press made.
  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  let generated = $state<number | null>(null);
  let generating = false;

  async function generate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const f = genFrom.trim();
    const t = genTo.trim();
    if ((f !== '' && !DATE.test(f)) || (t !== '' && !DATE.test(t))) {
      genError = 'Type a from and a to date as YYYY-MM-DD.';
      return;
    }
    if (f !== '' && t !== '' && t < f) {
      genError = 'The to-date must be on or after the from-date.';
      return;
    }
    generating = true;
    try {
      generated = await generatePeriods(f, t);
    } catch {
      genError = 'The periods could not be generated: the to-date must be on or after the from-date.';
    } finally {
      generating = false;
    }
  }

  // The fiscal year generator: its year as typed (the count and error are the month generator's).
  let fyYear = $state('');

  async function generateFy(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const y = fyYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Type the fiscal year as YYYY.';
      return;
    }
    generating = true;
    try {
      generated = await generateFiscalYear(y);
    } catch {
      genError = 'The fiscal year\'s periods could not be generated.';
    } finally {
      generating = false;
    }
  }

  // The quarter generator: its year as typed (the count and error are the month generator's).
  let quarterYear = $state('');

  async function generateQuarterly(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const y = quarterYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Type the year as YYYY.';
      return;
    }
    generating = true;
    try {
      generated = await generateQuarters(y);
    } catch {
      genError = 'The quarters could not be generated.';
    } finally {
      generating = false;
    }
  }

  const fiscalStart = $derived(Number(settings.fiscalStartMonth) || 1);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (n === '') {
      error = 'Type a name for the period.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      error = 'Type a from and a to date as YYYY-MM-DD.';
      return;
    }
    if (f > t) {
      error = 'The from-date must be on or before the to-date.';
      return;
    }
    const k = cap.trim();
    if (k !== '' && (!/^\d{1,9}$/.test(k) || Number(k) < 1)) {
      error = 'The cap must be a whole number of at least 1, or blank for none.';
      return;
    }
    const key = n.toLowerCase();
    if (periods.list.some((p) => p.name.toLowerCase() === key)) {
      error = 'A period with that name is already on the sheet.';
      return;
    }
    if (periods.list.some((p) => p.from <= t && f <= p.to)) {
      error = 'The dates overlap another period.';
      return;
    }
    submitting = true;
    try {
      await addPeriod(n, f, t, k);
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch {
      error = 'The period could not be added.';
    } finally {
      submitting = false;
    }
  }

  // The year end rollover: its year as typed, its error, and how many periods its last press made.
  let rolloverYearText = $state('');
  let rolloverMade = $state<number | null>(null);
  let rolloverError = $state('');
  let rollingOver = false; // a rollover is waiting for its answer: a second press is dropped

  async function submitRollover(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (rollingOver) return;
    rolloverMade = null;
    rolloverError = '';
    const y = rolloverYearText.trim();
    if (!/^\d{4}$/.test(y)) {
      rolloverError = 'Type the fiscal year to roll over as YYYY.';
      return;
    }
    rollingOver = true;
    try {
      rolloverMade = await rolloverYear(y);
    } catch {
      rolloverError = 'The year could not be rolled over: only a steward may, and the year must have periods.';
    } finally {
      rollingOver = false;
    }
  }

  // Undo the last rollover: it shares the rollover's error.
  async function pressUndoRollover(): Promise<void> {
    if (rollingOver) return;
    rolloverMade = null;
    rolloverError = '';
    rollingOver = true;
    try {
      await undoRollover();
    } catch {
      rolloverError = 'The rollover could not be undone: only the steward who made the last rollover may, on the same day, while no claim belongs to a period it made.';
    } finally {
      rollingOver = false;
    }
  }

  // The opening balances box: lines of name,period,amount, all added or none, and how many the last paste added.
  let openingText = $state('');
  let openingDone = $state<number | null>(null);
  let openingError = $state('');
  let openingBusy = false; // a paste is waiting for its answer: a second press is dropped

  async function submitOpenings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (openingBusy) return;
    openingDone = null;
    openingError = '';
    if (openingText.trim() === '') {
      openingError = 'Paste at least one line of name,period,amount.';
      return;
    }
    openingBusy = true;
    try {
      openingDone = await importOpenings(openingText);
      openingText = '';
    } catch {
      openingError = 'Nothing was added: every line must name a person and a period on the sheet and an amount of two decimals, 0.00 or more.';
    } finally {
      openingBusy = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>
  <form data-testid="period-form" onsubmit={submit}>
    <label>Name <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>From <input type="date" data-testid="period-form-from" bind:value={from} oninput={() => (error = '')} /></label>
    <label>To <input type="date" data-testid="period-form-to" bind:value={to} oninput={() => (error = '')} /></label>
    <label>Cap on open claims per person <input data-testid="period-form-cap" inputmode="numeric" placeholder="none" bind:value={cap} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="period-form-submit">Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="period-generate-form" onsubmit={generate}>
    <label>From <input type="date" data-testid="period-generate-from" bind:value={genFrom} oninput={() => (genError = '')} /></label>
    <label>To <input type="date" data-testid="period-generate-to" bind:value={genTo} oninput={() => (genError = '')} /></label>
    <button type="submit" data-testid="period-generate">Generate monthly periods</button>
    {#if generated !== null}<span>Made: <span data-testid="period-generated">{generated}</span></span>{/if}
    {#if genError}<p data-testid="period-generate-error" role="alert">{genError}</p>{/if}
  </form>

  <form data-testid="period-generate-fy-form" onsubmit={generateFy}>
    <label>Fiscal year <input data-testid="period-generate-fy-year" inputmode="numeric" placeholder="YYYY" bind:value={fyYear} oninput={() => (genError = '')} /></label>
    <button type="submit" data-testid="period-generate-fy">Generate fiscal year</button>
  </form>

  <form data-testid="period-generate-quarters-form" onsubmit={generateQuarterly}>
    <label>Year <input data-testid="period-generate-quarters-year" inputmode="numeric" placeholder="YYYY" bind:value={quarterYear} oninput={() => (genError = '')} /></label>
    <button type="submit" data-testid="period-generate-quarters">Generate quarters</button>
  </form>

  <form data-testid="rollover-form" onsubmit={submitRollover}>
    <label>Roll over fiscal year <input data-testid="rollover-year" inputmode="numeric" placeholder="YYYY" bind:value={rolloverYearText} oninput={() => (rolloverError = '')} /></label>
    <button type="submit" data-testid="rollover">Roll the year over</button>
    <button type="button" data-testid="rollover-undo" onclick={pressUndoRollover}>Undo the last rollover</button>
    {#if rolloverMade !== null}<span>Periods made: <span data-testid="rollover-made">{rolloverMade}</span></span>{/if}
    {#if rolloverError}<p data-testid="rollover-error" role="alert">{rolloverError}</p>{/if}
  </form>

  <form data-testid="opening-form" onsubmit={submitOpenings}>
    <label>
      Opening balances (name,period,amount per line)
      <textarea data-testid="opening-import" bind:value={openingText} rows="3" oninput={() => (openingError = '')}></textarea>
    </label>
    <button type="submit" data-testid="opening-import-submit">Add opening balances</button>
    {#if openingDone !== null}<span>Went through: <span data-testid="opening-import-done">{openingDone}</span></span>{/if}
    {#if openingError}<p data-testid="opening-error" role="alert">{openingError}</p>{/if}
  </form>

  <table data-testid="periods-list">
    <thead><tr><th>Name</th><th>From</th><th>To</th><th>Fiscal year</th><th>Due-total</th><th>Claims</th><th>Cap</th><th>Closed</th><th>Locked</th><th></th></tr></thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-fy">{fiscalYearOf(p.from, fiscalStart)}</td>
          <td data-testid="period-due-total">{figure(money(periodDueCents(p)))}</td>
          <td data-testid="period-claims-count">{periodClaimCount(p)}</td>
          <td data-testid="period-cap">{figure(p.cap ?? '')}</td>
          <td data-testid="period-closed">{p.closed ? 'yes' : p.soft ? 'soft' : 'no'}</td>
          <td data-testid="period-locked">{p.locked ? 'yes' : 'no'}</td>
          <td>
            <button type="button" data-testid="period-close" onclick={() => close(p)}>Close</button>
            <button type="button" data-testid="period-soft-close" onclick={() => softClose(p)}>Soft-close</button>
            <button type="button" data-testid="period-reopen" onclick={() => reopen(p)}>Reopen</button>
            <button type="button" data-testid="period-lock" onclick={() => setLocked(p, true)}>Lock</button>
            <button type="button" data-testid="period-unlock" onclick={() => setLocked(p, false)}>Unlock</button>
            {#if actionError?.id === p.id}<p data-testid="period-error" role="alert">{actionError.message}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
