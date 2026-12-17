<script lang="ts">
  import { fig } from '../locale.svelte';
  import { money, people } from '../people.svelte';
  import { fiscalYearOf } from '../settings.svelte';
  import { addPeriod, generatePeriods, generateFiscalYear, generateQuarters, closePeriod, softClosePeriod, reopenPeriod, lockPeriod, unlockPeriod, periodDue, periodClaimCount, periods, type Period } from '../periods.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let error = $state('');
  let saving = $state(false);

  let periodErrors = $state<Record<number, string>>({});
  let closing = $state<Record<number, boolean>>({});

  async function close(p: Period): Promise<void> {
    await act(p, closePeriod);
  }

  async function softClose(p: Period): Promise<void> {
    await act(p, softClosePeriod);
  }

  async function reopen(p: Period): Promise<void> {
    await act(p, reopenPeriod);
  }

  async function lock(p: Period): Promise<void> {
    await act(p, lockPeriod);
  }

  async function unlock(p: Period): Promise<void> {
    await act(p, unlockPeriod);
  }

  async function act(p: Period, action: (sheet: string, p: Period) => Promise<void>): Promise<void> {
    if (closing[p.id]) return;
    periodErrors[p.id] = '';
    closing[p.id] = true;
    try {
      await action(sheet, p);
    } catch (e) {
      periodErrors[p.id] = (e as Error).message;
    } finally {
      closing[p.id] = false;
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  let generated = $state('');
  let generating = $state(false);

  async function generate(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = '';
    generating = true;
    try {
      generated = String(await generatePeriods(sheet, genFrom, genTo));
    } catch (e) {
      genError = (e as Error).message;
    } finally {
      generating = false;
    }
  }

  let fyYear = $state('');

  async function generateFy(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = '';
    generating = true;
    try {
      generated = String(await generateFiscalYear(sheet, fyYear));
    } catch (e) {
      genError = (e as Error).message;
    } finally {
      generating = false;
    }
  }

  let quarterYear = $state('');

  async function generateQuartersOfYear(): Promise<void> {
    if (generating) return;
    genError = '';
    generated = '';
    generating = true;
    try {
      generated = String(await generateQuarters(sheet, quarterYear));
    } catch (e) {
      genError = (e as Error).message;
    } finally {
      generating = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addPeriod(sheet, name, from, to, cap);
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>
  <form data-testid="period-form" onsubmit={submit}>
    <label>Name <input data-testid="period-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>
      From
      <input data-testid="period-form-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>To <input data-testid="period-form-to" placeholder="YYYY-MM-DD" bind:value={to} oninput={() => (error = '')} /></label>
    <label>
      Cap
      <input data-testid="period-form-cap" inputmode="numeric" placeholder="open claims per person (blank: none)" bind:value={cap} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if error}<p role="alert" data-testid="period-form-error">{error}</p>{/if}
  </form>

  <div data-testid="period-generate-form">
    <label>
      From
      <input data-testid="period-generate-from" placeholder="YYYY-MM-DD (blank: today)" bind:value={genFrom} oninput={() => (genError = '')} />
    </label>
    <label>
      To
      <input data-testid="period-generate-to" placeholder="YYYY-MM-DD (blank: today)" bind:value={genTo} oninput={() => (genError = '')} />
    </label>
    <button type="button" data-testid="period-generate" disabled={generating} onclick={generate}>Generate monthly periods</button>
    <label>
      Fiscal year
      <input data-testid="period-generate-fy-year" inputmode="numeric" placeholder="YYYY" bind:value={fyYear} oninput={() => (genError = '')} />
    </label>
    <button type="button" data-testid="period-generate-fy" disabled={generating} onclick={generateFy}>Generate fiscal year</button>
    <label>
      Year
      <input data-testid="period-generate-quarters-year" inputmode="numeric" placeholder="YYYY" bind:value={quarterYear} oninput={() => (genError = '')} />
    </label>
    <button type="button" data-testid="period-generate-quarters" disabled={generating} onclick={generateQuartersOfYear}>Generate quarters</button>
    <span>made <span data-testid="period-generated">{generated}</span></span>
    {#if genError}<p role="alert" data-testid="period-generate-error">{genError}</p>{/if}
  </div>

  <ul data-testid="period-list">
    {#each periods.list as p (p.id)}
      <li data-testid="period-row-{p.name}">
        <span data-testid="period-name">{p.name}</span>
        <span data-testid="period-from">{p.from}</span> to <span data-testid="period-to">{p.to}</span>
        <span data-testid="period-fy">{fiscalYearOf(p.from)}</span>
        <span>due <span data-testid="period-due-total">{fig(money(periodDue(p, people.list)))}</span></span>
        <span>claims <span data-testid="period-claims-count">{periodClaimCount(p, people.list)}</span></span>
        <span>cap <span data-testid="period-cap">{fig(p.cap ?? '')}</span></span>
        <span>closed <span data-testid="period-closed">{p.closed ? (p.soft ? 'soft' : 'yes') : 'no'}</span></span>
        <button type="button" data-testid="period-close" disabled={closing[p.id]} onclick={() => close(p)}>Close</button>
        <button type="button" data-testid="period-soft-close" disabled={closing[p.id]} onclick={() => softClose(p)}>Soft close</button>
        <button type="button" data-testid="period-reopen" disabled={closing[p.id]} onclick={() => reopen(p)}>Reopen</button>
        <span>locked <span data-testid="period-locked">{p.locked ? 'yes' : 'no'}</span></span>
        <button type="button" data-testid="period-lock" disabled={closing[p.id]} onclick={() => lock(p)}>Lock</button>
        <button type="button" data-testid="period-unlock" disabled={closing[p.id]} onclick={() => unlock(p)}>Unlock</button>
        {#if periodErrors[p.id]}<p role="alert" data-testid="period-error">{periodErrors[p.id]}</p>{/if}
      </li>
    {/each}
  </ul>
</section>
