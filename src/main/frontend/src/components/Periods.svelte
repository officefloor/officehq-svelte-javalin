<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { fiscalYear } from '../api/settings';
  import { session } from '../session.svelte';
  import { addPeriod, closePeriod, generateFiscalYear, generatePeriods, generateQuarters, lockPeriod, reopenPeriod, softClosePeriod, unlockPeriod, type Period } from '../api/periods';

  // The sheet's periods, each with its due-total, and the form that adds one. Every period the
  // store returns goes to `onsaved`, which keeps the sheet's periods.
  let {
    sheetId,
    periods,
    dueTotal,
    claimsCount,
    onsaved,
  }: {
    sheetId: string;
    periods: Period[];
    /** The period's due-total as the screen shows it. */
    dueTotal: (period: Period) => string;
    /** How many claims are due by a day in the period, VOID and DELETED ones left out. */
    claimsCount: (period: Period) => number;
    onsaved: (period: Period) => void;
  } = $props();

  const sorted = $derived([...periods].sort((a, b) => a.from.localeCompare(b.from)));

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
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

  async function softClose(period: Period): Promise<void> {
    if (closing === period.id) return; // a second press before the first has answered
    delete periodErrors[period.id];
    if (period.closed || period.soft) {
      periodErrors[period.id] = `Period ${period.name} is already ${period.closed ? 'closed' : 'soft-closed'}.`;
      return;
    }
    closing = period.id;
    try {
      onsaved(await softClosePeriod(sheetId, period.id));
    } catch (e) {
      periodErrors[period.id] =
        e instanceof HttpError && e.status === 403
          ? 'Your role may not close a period on this sheet.'
          : e instanceof HttpError && e.status === 409
            ? `Period ${period.name} is already closed or soft-closed.`
            : 'Could not soft-close this period.';
    } finally {
      closing = null;
    }
  }

  async function reopen(period: Period): Promise<void> {
    if (closing === period.id) return; // a second press before the first has answered
    delete periodErrors[period.id];
    if (!period.closed && !period.soft) {
      periodErrors[period.id] = `Period ${period.name} is not closed.`;
      return;
    }
    if (period.locked) {
      periodErrors[period.id] = `Period ${period.name} is locked; unlock it to reopen it.`;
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
            ? `Period ${period.name} is not closed, or is locked.`
            : 'Could not reopen this period.';
    } finally {
      closing = null;
    }
  }

  /** Lock (`lock` true) or unlock a period: a steward's action; a locked period cannot be reopened. */
  async function setLocked(period: Period, lock: boolean): Promise<void> {
    if (closing === period.id) return; // a second press before the first has answered
    delete periodErrors[period.id];
    if (period.locked === lock) {
      periodErrors[period.id] = `Period ${period.name} is ${lock ? 'already locked' : 'not locked'}.`;
      return;
    }
    closing = period.id;
    try {
      onsaved(await (lock ? lockPeriod : unlockPeriod)(sheetId, period.id));
    } catch (e) {
      periodErrors[period.id] =
        e instanceof HttpError && e.status === 403
          ? `Only a steward may ${lock ? 'lock' : 'unlock'} a period.`
          : e instanceof HttpError && e.status === 409
            ? `Period ${period.name} is ${lock ? 'already locked' : 'not locked'}.`
            : `Could not ${lock ? 'lock' : 'unlock'} this period.`;
    } finally {
      closing = null;
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  /** How many periods the last generate made; blank while one runs. */
  let generated = $state('');
  let generating = $state(false);

  async function generate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return; // a second press before the first has answered
    genError = '';
    generated = '';
    const f = genFrom.trim();
    const t = genTo.trim();
    if ((f !== '' && !DATE.test(f)) || (t !== '' && !DATE.test(t))) {
      genError = 'Type the dates as YYYY-MM-DD (a blank date is the sheet\'s today).';
      return;
    }
    if (f !== '' && t !== '' && t < f) {
      genError = 'The to-date is on or after the from-date.';
      return;
    }
    generating = true;
    try {
      const made = await generatePeriods(sheetId, { from: f, to: t });
      made.forEach(onsaved);
      generated = String(made.length);
    } catch (e) {
      genError =
        e instanceof HttpError && e.status === 400
          ? 'The to-date is on or after the from-date.'
          : 'Could not generate periods.';
    } finally {
      generating = false;
    }
  }

  let fyYear = $state('');

  /** Generate the fiscal year typed: its twelve monthly periods, as the generator above makes them. */
  async function generateFy(): Promise<void> {
    if (generating) return; // a second press before the first has answered
    genError = '';
    generated = '';
    const y = fyYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Type the fiscal year as YYYY.';
      return;
    }
    generating = true;
    try {
      const made = await generateFiscalYear(sheetId, y);
      made.forEach(onsaved);
      generated = String(made.length);
    } catch (e) {
      genError =
        e instanceof HttpError && e.status === 400
          ? 'Type the fiscal year as YYYY.'
          : 'Could not generate the fiscal year.';
    } finally {
      generating = false;
    }
  }

  let quarterYear = $state('');

  /** Generate the four calendar quarters of the year typed, each as the period form would add it. */
  async function generateQuartersOfYear(): Promise<void> {
    if (generating) return; // a second press before the first has answered
    genError = '';
    generated = '';
    const y = quarterYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Type the year as YYYY.';
      return;
    }
    generating = true;
    try {
      const made = await generateQuarters(sheetId, y);
      made.forEach(onsaved);
      generated = String(made.length);
    } catch (e) {
      genError =
        e instanceof HttpError && e.status === 400 ? 'Type the year as YYYY.' : 'Could not generate the quarters.';
    } finally {
      generating = false;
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
    const k = cap.trim();
    if (n === '') {
      formError = 'A period needs a name.';
      return;
    }
    if ((f !== '' && !DATE.test(f)) || !DATE.test(t)) {
      formError = 'Type the dates as YYYY-MM-DD (a blank from-date is the sheet\'s today).';
      return;
    }
    if (k !== '' && (!/^\d{1,9}$/.test(k) || Number(k) < 1)) {
      formError = 'A cap is a whole number of at least 1 (blank for none).';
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
      onsaved(await addPeriod(sheetId, { name: n, from: f, to: t, cap: k }));
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch (e) {
      formError =
        e instanceof HttpError && e.status === 409
          ? 'That name is in use, or the period overlaps another one on this sheet.'
          : e instanceof HttpError && e.status === 400
          ? 'Check the dates and the cap (a whole number of at least 1, blank for none).'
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
    <label>
      Cap
      <input data-testid="period-form-cap" inputmode="numeric" placeholder="none" bind:value={cap}
        oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if formError}
      <p role="alert" data-testid="period-form-error">{formError}</p>
    {/if}
  </form>

  <form data-testid="period-generate-form" onsubmit={generate}>
    <label>
      From
      <input type="date" data-testid="period-generate-from" bind:value={genFrom} oninput={() => (genError = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="period-generate-to" bind:value={genTo} oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate" disabled={generating}>Generate monthly periods</button>
    <label>
      Fiscal year
      <input data-testid="period-generate-fy-year" inputmode="numeric" placeholder="YYYY" bind:value={fyYear}
        oninput={() => (genError = '')} />
    </label>
    <button type="button" data-testid="period-generate-fy" disabled={generating} onclick={generateFy}>
      Generate fiscal year
    </button>
    <label>
      Quarters of year
      <input data-testid="period-generate-quarters-year" inputmode="numeric" placeholder="YYYY"
        bind:value={quarterYear} oninput={() => (genError = '')} />
    </label>
    <button type="button" data-testid="period-generate-quarters" disabled={generating} onclick={generateQuartersOfYear}>
      Generate quarters
    </button>
    {#if generated !== ''}
      <span>Made <span data-testid="period-generated">{generated}</span></span>
    {/if}
    {#if genError}
      <p role="alert" data-testid="period-generate-error">{genError}</p>
    {/if}
  </form>

  <table data-testid="period-list">
    <thead>
      <tr><th>Name</th><th>From</th><th>To</th><th>Fiscal year</th><th>Due</th><th>Claims</th><th>Cap</th><th>Closed</th><th>Locked</th></tr>
    </thead>
    <tbody>
      {#each sorted as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-fy">{fiscalYear(p.from, session.fiscalStartMonth)}</td>
          <td data-testid="period-due-total">{fig(dueTotal(p))}</td>
          <td data-testid="period-claims-count">{claimsCount(p)}</td>
          <td data-testid="period-cap">{fig(p.cap ?? '')}</td>
          <td>
            <span data-testid="period-closed">{p.closed ? 'yes' : p.soft ? 'soft' : 'no'}</span>
            <button type="button" data-testid="period-close" disabled={closing === p.id}
              onclick={() => close(p)}>Close</button>
            <button type="button" data-testid="period-soft-close" disabled={closing === p.id}
              onclick={() => softClose(p)}>Soft-close</button>
            <button type="button" data-testid="period-reopen" disabled={closing === p.id}
              onclick={() => reopen(p)}>Reopen</button>
            {#if periodErrors[p.id]}
              <p role="alert" data-testid="period-error">{periodErrors[p.id]}</p>
            {/if}
          </td>
          <td>
            <span data-testid="period-locked">{p.locked ? 'yes' : 'no'}</span>
            <button type="button" data-testid="period-lock" disabled={closing === p.id}
              onclick={() => setLocked(p, true)}>Lock</button>
            <button type="button" data-testid="period-unlock" disabled={closing === p.id}
              onclick={() => setLocked(p, false)}>Unlock</button>
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
