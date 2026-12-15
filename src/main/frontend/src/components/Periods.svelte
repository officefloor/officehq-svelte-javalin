<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { money } from '../claims.svelte';
  import { people } from '../people.svelte';
  import { addPeriod, generatePeriods, generateFiscalYear, generateQuarters, rollover, undoRollover, closePeriod, softClosePeriod, reopenPeriod, setPeriodLocked, periods, type Period } from '../periods.svelte';
  import { periodClaimsCount, periodDueCents } from '../figures.svelte';
  import { fiscalYearOf } from '../settings.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let error = $state('');
  let saving = $state(false);

  let rowErrors = $state<Record<number, string>>({});
  let closing = $state<Record<number, boolean>>({});

  async function close(p: Period): Promise<void> {
    if (closing[p.id]) return;
    rowErrors[p.id] = '';
    closing[p.id] = true;
    try {
      await closePeriod(sheet, p.id);
    } catch (e) {
      rowErrors[p.id] = e instanceof HttpError && e.status === 403
        ? 'Your role cannot close a period.'
        : e instanceof HttpError && e.status === 409
        ? 'That period is already closed.'
        : 'Could not close that period.';
    } finally {
      closing[p.id] = false;
    }
  }

  async function softClose(p: Period): Promise<void> {
    if (closing[p.id]) return;
    rowErrors[p.id] = '';
    closing[p.id] = true;
    try {
      await softClosePeriod(sheet, p.id);
    } catch (e) {
      rowErrors[p.id] = e instanceof HttpError && e.status === 403
        ? 'Your role cannot close a period.'
        : e instanceof HttpError && e.status === 409
        ? 'That period is already closed.'
        : 'Could not soft-close that period.';
    } finally {
      closing[p.id] = false;
    }
  }

  async function reopen(p: Period): Promise<void> {
    if (closing[p.id]) return;
    rowErrors[p.id] = '';
    closing[p.id] = true;
    try {
      await reopenPeriod(sheet, p.id);
    } catch (e) {
      rowErrors[p.id] = e instanceof HttpError && e.status === 403
        ? 'Your role cannot reopen a period.'
        : e instanceof HttpError && e.status === 409
          ? (p.locked ? 'That period is locked.' : 'That period is not closed.')
          : 'Could not reopen that period.';
    } finally {
      closing[p.id] = false;
    }
  }

  async function setLocked(p: Period, lock: boolean): Promise<void> {
    if (closing[p.id]) return;
    rowErrors[p.id] = '';
    closing[p.id] = true;
    try {
      await setPeriodLocked(sheet, p.id, lock);
    } catch (e) {
      rowErrors[p.id] = e instanceof HttpError && e.status === 403
        ? 'Only a steward can lock or unlock a period.'
        : e instanceof HttpError && e.status === 409
          ? (lock ? 'That period is already locked.' : 'That period is not locked.')
          : lock ? 'Could not lock that period.' : 'Could not unlock that period.';
    } finally {
      closing[p.id] = false;
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  let generated = $state<number | null>(null);
  let generating = $state(false);

  async function generate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const f = genFrom.trim();
    const t = genTo.trim();
    if (!DATE.test(f) || !DATE.test(t)) {
      genError = 'Generating periods needs a from-date and a to-date, yyyy-mm-dd.';
      return;
    }
    if (t < f) {
      genError = 'The to-date is on or after the from-date.';
      return;
    }
    generating = true;
    try {
      generated = await generatePeriods(sheet, f, t);
    } catch {
      genError = 'Could not generate those periods.';
    } finally {
      generating = false;
    }
  }

  let fyYear = $state('');

  async function generateFy(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const y = fyYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Generating a fiscal year needs a year, yyyy.';
      return;
    }
    generating = true;
    try {
      generated = await generateFiscalYear(sheet, y);
    } catch {
      genError = 'Could not generate that fiscal year.';
    } finally {
      generating = false;
    }
  }

  let quarterYear = $state('');

  async function generateQuarterly(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const y = quarterYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Generating quarters needs a year, yyyy.';
      return;
    }
    generating = true;
    try {
      generated = await generateQuarters(sheet, y);
    } catch {
      genError = 'Could not generate those quarters.';
    } finally {
      generating = false;
    }
  }

  let rolloverYear = $state('');
  let rolloverError = $state('');
  let rolledOver = $state<number | null>(null);
  let rolling = $state(false);

  async function rollYear(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (rolling) return;
    rolloverError = '';
    rolledOver = null;
    const y = rolloverYear.trim();
    if (!/^\d{4}$/.test(y)) {
      rolloverError = 'Rolling a year over needs a year, yyyy.';
      return;
    }
    rolling = true;
    try {
      rolledOver = await rollover(sheet, y);
    } catch (e) {
      rolloverError = e instanceof HttpError && e.status === 403
        ? 'Only a steward can roll the year over.'
        : e instanceof HttpError && e.status === 409
          ? 'That fiscal year has no periods.'
          : 'Could not roll that year over.';
    } finally {
      rolling = false;
    }
  }

  async function undoLastRollover(): Promise<void> {
    if (rolling) return;
    rolloverError = '';
    rolling = true;
    try {
      await undoRollover(sheet);
    } catch (e) {
      const title = e instanceof HttpError && e.body && typeof e.body === 'object' && 'title' in e.body
        ? String((e.body as { title: unknown }).title) : '';
      rolloverError = title ? `Could not undo the rollover: ${title}.` : 'Could not undo the rollover.';
    } finally {
      rolling = false;
    }
  }

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  const dueTotal = (p: Period): number => periodDueCents(p, people.list);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing
    error = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (n === '') {
      error = 'A period needs a name.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      error = 'A period runs from a date to a date, yyyy-mm-dd.';
      return;
    }
    if (f > t) {
      error = 'A period\'s from-date is on or before its to-date.';
      return;
    }
    const k = cap.trim();
    if (k !== '' && (!/^\d{1,6}$/.test(k) || Number(k) < 1)) {
      error = 'A cap is a whole number of at least 1, or blank for none.';
      return;
    }
    saving = true;
    try {
      await addPeriod(sheet, n, f, t, k);
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch (e) {
      error = e instanceof HttpError && e.status === 409
        ? 'That name is already in use, or those dates overlap another period.'
        : 'Could not add that period.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h3>Periods</h3>
  <table data-testid="periods-list">
    <thead>
      <tr><th>Name</th><th>From</th><th>To</th><th>Due total</th><th>Closed</th><th>Fiscal year</th><th>Cap</th><th>Locked</th><th>Claims</th><th></th></tr>
    </thead>
    <tbody>
      {#each periods.list as p (p.id)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-due-total">{fig(money(dueTotal(p)))}</td>
          <td data-testid="period-closed">{p.closed ? 'yes' : p.softClosed ? 'soft' : 'no'}</td>
          <td data-testid="period-fy">{fiscalYearOf(p.from)}</td>
          <td data-testid="period-cap">{fig(p.cap ?? '')}</td>
          <td data-testid="period-locked">{p.locked ? 'yes' : 'no'}</td>
          <td data-testid="period-claims-count">{periodClaimsCount(p)}</td>
          <td>
            {#if !p.closed}
              <button type="button" data-testid="period-close" disabled={closing[p.id]} onclick={() => close(p)}>
                Close
              </button>
            {/if}
            <button type="button" data-testid="period-soft-close" disabled={closing[p.id]} onclick={() => softClose(p)}>
              Soft-close
            </button>
            <button type="button" data-testid="period-reopen" disabled={closing[p.id]} onclick={() => reopen(p)}>
              Reopen
            </button>
            <button type="button" data-testid="period-lock" disabled={closing[p.id]} onclick={() => setLocked(p, true)}>
              Lock
            </button>
            <button type="button" data-testid="period-unlock" disabled={closing[p.id]} onclick={() => setLocked(p, false)}>
              Unlock
            </button>
            {#if rowErrors[p.id]}<p data-testid="period-error" role="alert">{rowErrors[p.id]}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input data-testid="period-form-from" type="date" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input data-testid="period-form-to" type="date" bind:value={to} oninput={() => (error = '')} />
    </label>
    <label>
      Cap
      <input data-testid="period-form-cap" inputmode="numeric" placeholder="none" bind:value={cap}
        oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
  </form>

  <form data-testid="period-generate-form" onsubmit={generate}>
    <label>
      From
      <input data-testid="period-generate-from" type="date" bind:value={genFrom} oninput={() => (genError = '')} />
    </label>
    <label>
      To
      <input data-testid="period-generate-to" type="date" bind:value={genTo} oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate" disabled={generating}>Generate monthly periods</button>
    {#if generated !== null}<span>Made: <span data-testid="period-generated">{generated}</span></span>{/if}
    {#if genError}<p data-testid="period-generate-error" role="alert">{genError}</p>{/if}
  </form>

  <form data-testid="period-generate-fy-form" onsubmit={generateFy}>
    <label>
      Fiscal year
      <input data-testid="period-generate-fy-year" inputmode="numeric" placeholder="yyyy" bind:value={fyYear}
        oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate-fy" disabled={generating}>Generate fiscal year</button>
  </form>

  <form data-testid="rollover-form" onsubmit={rollYear}>
    <label>
      Roll over fiscal year
      <input data-testid="rollover-year" inputmode="numeric" placeholder="yyyy" bind:value={rolloverYear}
        oninput={() => (rolloverError = '')} />
    </label>
    <button type="submit" data-testid="rollover" disabled={rolling}>Roll year over</button>
    <button type="button" data-testid="rollover-undo" disabled={rolling} onclick={undoLastRollover}>Undo last rollover</button>
    {#if rolledOver !== null}<span>Made: <span data-testid="rollover-made">{rolledOver}</span></span>{/if}
    {#if rolloverError}<p data-testid="rollover-error" role="alert">{rolloverError}</p>{/if}
  </form>

  <form data-testid="period-generate-quarters-form" onsubmit={generateQuarterly}>
    <label>
      Quarters of year
      <input data-testid="period-generate-quarters-year" inputmode="numeric" placeholder="yyyy" bind:value={quarterYear}
        oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate-quarters" disabled={generating}>Generate quarters</button>
  </form>
</section>
