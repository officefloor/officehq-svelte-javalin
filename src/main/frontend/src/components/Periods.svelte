<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { floor } from '../state/floor.svelte';
  import { session, viewDay } from '../state/session.svelte';
  import { late } from '../state/late.svelte';
  import { HttpError } from '../api/http';
  import { money } from '../api/claims';
  import type { Person } from '../api/people';
  import type { Rates } from '../api/rates';
  import { DATE } from '../api/rates';
  import { fiscal, fiscalYear } from '../state/fiscal.svelte';
  import { addPeriod, generatePeriods, generateFiscalYear, generateQuarters, rolloverYear, undoRollover, importOpenings, closePeriod, softClosePeriod, reopenPeriod, lockPeriod, periodDueCents, periodClaimsCount, type Period } from '../api/periods';

  // What a claim's late charge is worked out from.
  let lateTerms = $derived({ today: viewDay(), pct: late.pct, policyDate: late.policyDate, rounding: late.rounding });

  let { periods, people, rates, onchange }: {
    periods: Period[];
    /** Everyone on the sheet with their claims; a period's due-total sums the counting claims in it. */
    people: Person[];
    rates: Rates;
    onchange: (periods: Period[]) => void;
  } = $props();

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let error = $state('');
  let saving = $state(false);

  /** The period whose last action was refused, and why. */
  let actionError = $state<{ id: number; message: string } | null>(null);

  async function close(p: Period): Promise<void> {
    actionError = null;
    try {
      onchange(await closePeriod(session.sheet, p.id));
    } catch (e) {
      actionError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Your role may not close a period on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'This period is already closed.'
          : 'Could not close this period.',
      };
    }
  }

  async function softClose(p: Period): Promise<void> {
    actionError = null;
    try {
      onchange(await softClosePeriod(session.sheet, p.id));
    } catch (e) {
      actionError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Your role may not close a period on this sheet.'
          : e instanceof HttpError && e.status === 409
          ? 'This period is already closed or soft-closed.'
          : 'Could not soft-close this period.',
      };
    }
  }

  async function reopen(p: Period): Promise<void> {
    actionError = null;
    try {
      onchange(await reopenPeriod(session.sheet, p.id));
    } catch (e) {
      actionError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Your role may not reopen a period on this sheet.'
          : e instanceof HttpError && e.status === 409
            ? 'This period is not closed, or is locked.'
            : 'Could not reopen this period.',
      };
    }
  }

  async function setLocked(p: Period, lock: boolean): Promise<void> {
    actionError = null;
    try {
      onchange(await lockPeriod(session.sheet, p.id, lock));
    } catch (e) {
      actionError = {
        id: p.id,
        message: e instanceof HttpError && e.status === 403
          ? 'Only a steward may lock or unlock a period.'
          : e instanceof HttpError && e.status === 409
            ? (lock ? 'This period is already locked.' : 'This period is not locked.')
            : `Could not ${lock ? 'lock' : 'unlock'} this period.`,
      };
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  let generating = $state(false);
  /** How many the last generate made; null while none is shown (cleared as a generate starts). */
  let generated = $state<number | null>(null);

  async function generate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const input = { from: genFrom.trim(), to: genTo.trim() };
    if ((input.from && !DATE.test(input.from)) || !DATE.test(input.to)) {
      genError = 'Type the dates as YYYY-MM-DD (a blank from-date is today).';
      return;
    }
    if (input.to < (input.from || session.today)) {
      genError = 'The to-date must be on or after the from-date.';
      return;
    }
    generating = true;
    try {
      const result = await generatePeriods(session.sheet, input);
      onchange(result.periods);
      generated = result.made;
    } catch (e) {
      genError = e instanceof HttpError && e.status === 400
        ? 'The to-date must be on or after the from-date.'
        : 'Could not generate periods.';
    } finally {
      generating = false;
    }
  }

  let genYear = $state('');
  let quarterYear = $state('');

  async function generateQuarterly(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = null;
    const year = quarterYear.trim();
    if (!/^\d{4}$/.test(year) || Number(year) < 1) {
      genError = 'Type the year as YYYY.';
      return;
    }
    generating = true;
    try {
      const result = await generateQuarters(session.sheet, year);
      onchange(result.periods);
      generated = result.made;
    } catch {
      genError = 'Could not generate the quarters.';
    } finally {
      generating = false;
    }
  }

  let openingText = $state('');
  let openingSet = $state<number | null>(null);
  let openingError = $state('');
  let openingBusy = $state(false);

  async function submitOpenings(e: SubmitEvent): Promise<void> {
    e.preventDefault();
    if (openingBusy) return;
    openingError = '';
    openingSet = null;
    openingBusy = true;
    try {
      const result = await importOpenings(session.sheet, openingText);
      onchange(result.periods);
      openingSet = result.set;
    } catch (err) {
      openingError = err instanceof HttpError && err.status === 400
        ? 'Each line must be name,period,amount: a person on the sheet, a period on the sheet, and an amount of 0.00 or more with two decimals. Nothing was set.'
        : 'Could not set the opening balances.';
    } finally {
      openingBusy = false;
    }
  }

  async function generateFy(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = null;
    const year = genYear.trim();
    if (!/^\d{4}$/.test(year) || Number(year) < 1) {
      genError = 'Type the fiscal year as a year, YYYY.';
      return;
    }
    generating = true;
    try {
      const result = await generateFiscalYear(session.sheet, year);
      onchange(result.periods);
      generated = result.made;
    } catch {
      genError = 'Could not generate the fiscal year.';
    } finally {
      generating = false;
    }
  }

  let rollYear = $state('');
  let rolled = $state<number | null>(null);
  let rollError = $state('');
  let rolling = $state(false);

  async function rollover(e: SubmitEvent): Promise<void> {
    e.preventDefault();
    if (rolling) return;
    rollError = '';
    rolled = null;
    const year = rollYear.trim();
    if (!/^\d{4}$/.test(year) || Number(year) < 1) {
      rollError = 'Type the fiscal year as a year, YYYY.';
      return;
    }
    rolling = true;
    try {
      const result = await rolloverYear(session.sheet, year);
      onchange(result.periods);
      rolled = result.made;
    } catch (err) {
      rollError = err instanceof HttpError && err.status === 403
        ? 'Only a steward may roll the year over.'
        : err instanceof HttpError && err.status === 409
          ? `FY${year} has no periods to roll over.`
          : 'Could not roll the year over.';
    } finally {
      rolling = false;
    }
  }

  async function undoRolloverNow(): Promise<void> {
    if (rolling) return;
    rollError = '';
    rolled = null;
    rolling = true;
    try {
      onchange(await undoRollover(session.sheet));
    } catch (err) {
      rollError = err instanceof HttpError && err.status === 403
        ? 'Only the steward who rolled the year over may undo it.'
        : err instanceof HttpError && err.status === 409
          ? 'The last rollover cannot be undone: it is already undone, was made on an earlier day, or a claim belongs to a period it made.'
          : 'Could not undo the rollover.';
    } finally {
      rolling = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing more
    error = '';
    const input = { name: name.trim(), from: from.trim(), to: to.trim(), cap: cap.trim() };
    if (!input.name) {
      error = 'Type a name.';
      return;
    }
    if ((input.from && !DATE.test(input.from)) || !DATE.test(input.to)) {
      error = 'Type the dates as YYYY-MM-DD (a blank from-date is today).';
      return;
    }
    if (input.to < (input.from || session.today)) {
      error = 'The to-date must be on or after the from-date.';
      return;
    }
    if (input.cap && (!/^[0-9]+$/.test(input.cap) || Number(input.cap) < 1)) {
      error = 'The cap must be a whole number of at least 1, or blank for none.';
      return;
    }
    saving = true;
    try {
      onchange(await addPeriod(session.sheet, input));
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch (e) {
      error = e instanceof HttpError && e.status === 409
        ? 'That name is in use, or the dates overlap another period.'
        : 'Could not add this period.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>
  {#if periods.length > 0}
    <ul data-testid="periods-list">
      {#each periods as p (p.id)}
        <li data-testid="period-row-{p.name}">
          <span data-testid="period-name">{p.name}</span>
          <span data-testid="period-from">{p.from}</span> to <span data-testid="period-to">{p.to}</span>
          <span>due <span data-testid="period-due-total">{fig(money(periodDueCents(p, people, rates, floor.dated, lateTerms)))}</span></span>
          <span>claims <span data-testid="period-claims-count">{periodClaimsCount(p, people)}</span></span>
          <span>cap <span data-testid="period-cap">{fig(p.cap ?? '')}</span></span>
          <span data-testid="period-fy">{fiscalYear(p.from, fiscal.startMonth)}</span>
          <span>closed <span data-testid="period-closed">{p.closed ? 'yes' : p.softClosed ? 'soft' : 'no'}</span></span>
          <button type="button" data-testid="period-close" onclick={() => close(p)}>Close</button>
          <button type="button" data-testid="period-soft-close" onclick={() => softClose(p)}>Soft-close</button>
          <button type="button" data-testid="period-reopen" onclick={() => reopen(p)}>Reopen</button>
          <span>locked <span data-testid="period-locked">{p.locked ? 'yes' : 'no'}</span></span>
          <button type="button" data-testid="period-lock" onclick={() => setLocked(p, true)}>Lock</button>
          <button type="button" data-testid="period-unlock" onclick={() => setLocked(p, false)}>Unlock</button>
          {#if actionError?.id === p.id}<p data-testid="period-error" role="alert">{actionError.message}</p>{/if}
        </li>
      {/each}
    </ul>
  {/if}

  <form data-testid="period-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} />
    </label>
    <label>
      From (blank: today)
      <input type="date" data-testid="period-form-from" bind:value={from} />
    </label>
    <label>
      To
      <input type="date" data-testid="period-form-to" bind:value={to} />
    </label>
    <label>
      Open claims per person (blank: no cap)
      <input inputmode="numeric" data-testid="period-form-cap" bind:value={cap} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="period-generate-form" onsubmit={generate} oninput={() => (genError = '')}>
    <label>
      From (blank: today)
      <input type="date" data-testid="period-generate-from" bind:value={genFrom} />
    </label>
    <label>
      To
      <input type="date" data-testid="period-generate-to" bind:value={genTo} />
    </label>
    <button type="submit" data-testid="period-generate" disabled={generating}>Generate monthly periods</button>
    <label>
      Fiscal year (YYYY)
      <input data-testid="period-generate-fy-year" inputmode="numeric" placeholder="YYYY" bind:value={genYear}
        onkeydown={(e) => { if (e.key === 'Enter') { e.preventDefault(); generateFy(); } }} />
    </label>
    <button type="button" data-testid="period-generate-fy" disabled={generating} onclick={generateFy}>Generate fiscal year</button>
    <label>
      Calendar year (YYYY)
      <input data-testid="period-generate-quarters-year" inputmode="numeric" placeholder="YYYY" bind:value={quarterYear}
        onkeydown={(e) => { if (e.key === 'Enter') { e.preventDefault(); generateQuarterly(); } }} />
    </label>
    <button type="button" data-testid="period-generate-quarters" disabled={generating} onclick={generateQuarterly}>Generate quarters</button>
    {#if generated !== null}<span>made <span data-testid="period-generated">{generated}</span></span>{/if}
    {#if genError}<p data-testid="period-generate-error" role="alert">{genError}</p>{/if}
  </form>

  <form data-testid="rollover-form" onsubmit={rollover} oninput={() => (rollError = '')}>
    <label>
      Roll over fiscal year (YYYY)
      <input data-testid="rollover-year" inputmode="numeric" placeholder="YYYY" bind:value={rollYear} />
    </label>
    <button type="submit" data-testid="rollover" disabled={rolling}>Roll the year over</button>
    <button type="button" data-testid="rollover-undo" disabled={rolling} onclick={undoRolloverNow}>Undo the last rollover</button>
    {#if rolled !== null}<span>made <span data-testid="rollover-made">{rolled}</span> periods</span>{/if}
    {#if rollError}<p data-testid="rollover-error" role="alert">{rollError}</p>{/if}
  </form>

  <form data-testid="opening-import-form" onsubmit={submitOpenings} oninput={() => (openingError = '')}>
    <label>
      Opening balances (one per line: name,period,amount)
      <textarea data-testid="opening-import" rows="4" bind:value={openingText}></textarea>
    </label>
    <button type="submit" data-testid="opening-import-submit" disabled={openingBusy}>Set opening balances</button>
    {#if openingSet !== null}<p>Set <span data-testid="opening-import-done">{openingSet}</span> lines</p>{/if}
    {#if openingError}<p data-testid="opening-error" role="alert">{openingError}</p>{/if}
  </form>
</section>
