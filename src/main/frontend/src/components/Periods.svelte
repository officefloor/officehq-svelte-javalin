<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import { periods, addPeriod, generatePeriods, generateFiscalYear, generateQuarters, rollover, undoRollover, closePeriod, softClosePeriod, reopenPeriod, setPeriodLocked, periodDue, periodClaimCount } from '../state/periods.svelte';
  import { people } from '../state/people.svelte';
  import { fiscalYear } from '../state/settings.svelte';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  // The last refused action on a period, by its name; cleared when the next action on it is taken.
  let rowErrors = $state<Record<string, string>>({});
  let closing = new Set<string>();

  async function close(name: string): Promise<void> {
    if (closing.has(name)) return;
    closing.add(name);
    delete rowErrors[name];
    try {
      await closePeriod(name);
    } catch {
      rowErrors[name] = 'Could not close the period: it is already closed, or your role may not close one.';
    } finally {
      closing.delete(name);
    }
  }

  async function softClose(name: string): Promise<void> {
    if (closing.has(name)) return;
    closing.add(name);
    delete rowErrors[name];
    try {
      await softClosePeriod(name);
    } catch {
      rowErrors[name] = 'Could not soft-close the period: it is already closed or soft-closed, or your role may not close one.';
    } finally {
      closing.delete(name);
    }
  }

  async function reopen(name: string): Promise<void> {
    if (closing.has(name)) return;
    closing.add(name);
    delete rowErrors[name];
    try {
      await reopenPeriod(name);
    } catch {
      rowErrors[name] = 'Could not reopen the period: only a closed or soft-closed period, and only by a role allowed to reopen.';
    } finally {
      closing.delete(name);
    }
  }

  async function lock(name: string, locked: boolean): Promise<void> {
    if (closing.has(name)) return;
    closing.add(name);
    delete rowErrors[name];
    try {
      await setPeriodLocked(name, locked);
    } catch {
      rowErrors[name] = locked
        ? 'Could not lock the period: it is already locked, or only a steward may lock one.'
        : 'Could not unlock the period: it is not locked, or only a steward may unlock one.';
    } finally {
      closing.delete(name);
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  // The last generate's count; cleared while the next one runs.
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
      genError = 'Type the dates as yyyy-mm-dd.';
      return;
    }
    generating = true;
    try {
      generated = await generatePeriods(f, t);
    } catch {
      genError = 'Could not generate periods: the to-date must be on or after the from-date.';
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
      genError = 'Type the fiscal year as yyyy.';
      return;
    }
    generating = true;
    try {
      generated = await generateFiscalYear(y);
    } catch {
      genError = 'Could not generate the fiscal year\'s periods.';
    } finally {
      generating = false;
    }
  }

  let rolloverYear = $state('');
  let rolloverError = $state('');
  // The last rollover's count of periods made; cleared while the next one runs.
  let rolledOver = $state<number | null>(null);
  let rolling = false;

  async function rollYearOver(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (rolling) return;
    rolloverError = '';
    rolledOver = null;
    const y = rolloverYear.trim();
    if (!/^\d{4}$/.test(y)) {
      rolloverError = 'Type the fiscal year to roll over as yyyy.';
      return;
    }
    rolling = true;
    try {
      rolledOver = await rollover(y);
    } catch {
      rolloverError = 'Could not roll the year over: only a steward may, and the year must have periods.';
    } finally {
      rolling = false;
    }
  }

  async function undoYearRollover(): Promise<void> {
    if (rolling) return;
    rolloverError = '';
    rolledOver = null;
    rolling = true;
    try {
      await undoRollover();
    } catch {
      rolloverError = 'Could not undo the rollover: only the steward who made the last rollover may, on the day it was made, and only while no claim belongs to a period it made.';
    } finally {
      rolling = false;
    }
  }

  let quarterYear = $state('');

  async function generateQuarterPeriods(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return;
    genError = '';
    generated = null;
    const y = quarterYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Type the year as yyyy.';
      return;
    }
    generating = true;
    try {
      generated = await generateQuarters(y);
    } catch {
      genError = 'Could not generate the year\'s quarters.';
    } finally {
      generating = false;
    }
  }

  const sorted = $derived([...periods.list].sort((a, b) => a.from.localeCompare(b.from)));

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    if (!n) {
      error = 'Type a name for the period.';
      return;
    }
    if (!DATE.test(f) || !DATE.test(t)) {
      error = 'Type a from-date and a to-date (yyyy-mm-dd).';
      return;
    }
    if (t < f) {
      error = 'The to-date must be on or after the from-date.';
      return;
    }
    const c = cap.trim();
    if (c && !/^[1-9]\d{0,8}$/.test(c)) {
      error = 'The cap must be a whole number of at least 1, or blank for none.';
      return;
    }
    busy = true;
    try {
      await addPeriod(n, f, t, c);
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch {
      error = 'Could not add the period: its name is taken or it overlaps another period.';
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      From
      <input type="date" data-testid="period-form-from" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input type="date" data-testid="period-form-to" bind:value={to} oninput={() => (error = '')} />
    </label>
    <label>
      Open-claim cap
      <input data-testid="period-form-cap" inputmode="numeric" placeholder="none" bind:value={cap} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit">Add period</button>
    {#if error}<p data-testid="period-form-error" role="alert">{error}</p>{/if}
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
    <button type="submit" data-testid="period-generate">Generate monthly periods</button>
    {#if generated !== null}<span>Made <strong data-testid="period-generated">{generated}</strong></span>{/if}
    {#if genError}<p data-testid="period-generate-error" role="alert">{genError}</p>{/if}
  </form>

  <form data-testid="period-generate-fy-form" onsubmit={generateFy}>
    <label>
      Fiscal year
      <input data-testid="period-generate-fy-year" inputmode="numeric" placeholder="yyyy" bind:value={fyYear} oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate-fy">Generate fiscal year</button>
  </form>

  <form data-testid="rollover-form" onsubmit={rollYearOver}>
    <label>
      Roll over fiscal year
      <input data-testid="rollover-year" inputmode="numeric" placeholder="yyyy" bind:value={rolloverYear} oninput={() => (rolloverError = '')} />
    </label>
    <button type="submit" data-testid="rollover">Roll year over</button>
    <button type="button" data-testid="rollover-undo" onclick={undoYearRollover}>Undo last rollover</button>
    {#if rolledOver !== null}<span>Made <strong data-testid="rollover-made">{rolledOver}</strong></span>{/if}
    {#if rolloverError}<p data-testid="rollover-error" role="alert">{rolloverError}</p>{/if}
  </form>

  <form data-testid="period-generate-quarters-form" onsubmit={generateQuarterPeriods}>
    <label>
      Year
      <input data-testid="period-generate-quarters-year" inputmode="numeric" placeholder="yyyy" bind:value={quarterYear} oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate-quarters">Generate quarters</button>
  </form>

  <table data-testid="period-list">
    <thead><tr><th>Period</th><th>From</th><th>To</th><th>FY</th><th>Cap</th><th>Due-total</th><th>Closed</th><th>Locked</th><th>Claims</th><th></th></tr></thead>
    <tbody>
      {#each sorted as p (p.name)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-fy">{fiscalYear(p.from)}</td>
          <td data-testid="period-cap">{figure(p.cap ?? '')}</td>
          <td data-testid="period-due-total">{figure(periodDue(p, people.list))}</td>
          <td data-testid="period-closed">{p.closed ? 'yes' : p.soft ? 'soft' : 'no'}</td>
          <td data-testid="period-locked">{p.locked ? 'yes' : 'no'}</td>
          <td data-testid="period-claims-count">{periodClaimCount(p)}</td>
          <td>
            {#if !p.closed}
              <button type="button" data-testid="period-close" onclick={() => close(p.name)}>Close</button>
              <button type="button" data-testid="period-soft-close" onclick={() => softClose(p.name)}>Soft-close</button>
            {/if}
            <button type="button" data-testid="period-reopen" onclick={() => reopen(p.name)}>Reopen</button>
            <button type="button" data-testid="period-lock" onclick={() => lock(p.name, true)}>Lock</button>
            <button type="button" data-testid="period-unlock" onclick={() => lock(p.name, false)}>Unlock</button>
            {#if rowErrors[p.name]}<p data-testid="period-error" role="alert">{rowErrors[p.name]}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
