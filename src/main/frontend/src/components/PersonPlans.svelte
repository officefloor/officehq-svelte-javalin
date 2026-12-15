<script lang="ts">
  import { figure } from '../locale.svelte';
  import { plansOf, addPlan, nextDates, pausePlan, changePlanAmount } from '../plans.svelte';
  import { session, shownToday } from '../session.svelte';
  import { AMOUNT } from '../claims.svelte';
  import { DATE } from '../rates.svelte';

  let { personId }: { personId: number } = $props();

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let end = $state('');
  let target = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  const shown = $derived(plansOf(personId));

  // Each plan row's own error: cleared as soon as the next action on that row is taken.
  let rowErrors = $state<Record<number, string>>({});
  let pausing = new Set<number>(); // a pause/resume waiting for its answer: a second one is dropped

  async function togglePause(planId: number, on: boolean): Promise<void> {
    if (pausing.has(planId)) return;
    rowErrors[planId] = '';
    pausing.add(planId);
    try {
      await pausePlan(planId, on);
    } catch {
      rowErrors[planId] = on ? 'The plan could not be paused.' : 'The plan could not be resumed.';
    } finally {
      pausing.delete(planId);
    }
  }

  // Each plan row's new-amount entry.
  let newAmounts = $state<Record<number, string>>({});
  let changing = new Set<number>(); // an amount change waiting for its answer: a second one is dropped

  async function saveAmount(planId: number): Promise<void> {
    if (changing.has(planId)) return;
    rowErrors[planId] = '';
    const a = (newAmounts[planId] ?? '').trim();
    if (!AMOUNT.test(a) || Number(a) <= 0) {
      rowErrors[planId] = 'Type an amount more than 0, with up to two decimals.';
      return;
    }
    changing.add(planId);
    try {
      await changePlanAmount(planId, a);
      newAmounts[planId] = '';
    } catch {
      rowErrors[planId] = 'The amount could not be changed.';
    } finally {
      changing.delete(planId);
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    const a = amount.trim();
    const s = start.trim();
    const n = every.trim();
    const dm = day.trim();
    const e = end.trim();
    const sh = target.trim();
    if (!AMOUNT.test(a) || Number(a) <= 0) {
      error = 'Type an amount more than 0, with up to two decimals.';
      return;
    }
    if ((n === '') === (dm === '')) {
      error = 'Give either every N days or a day of the month.';
      return;
    }
    if (n !== '' && (!/^\d+$/.test(n) || Number(n) < 1)) {
      error = 'Every must be a whole number of days, at least 1.';
      return;
    }
    if (dm !== '' && (!/^\d+$/.test(dm) || Number(dm) < 1 || Number(dm) > 31)) {
      error = 'The day of the month must be a whole number from 1 to 31.';
      return;
    }
    if (!DATE.test(s) || !DATE.test(e)) {
      error = 'Type a start and an end date as YYYY-MM-DD.';
      return;
    }
    if (e < s) {
      error = 'The end date must be on or after the start date.';
      return;
    }
    submitting = true;
    try {
      await addPlan(personId, { amount: a, start: s, every: n, day: dm, end: e, target: sh });
      amount = '';
      start = '';
      every = '';
      day = '';
      end = '';
      target = '';
    } catch {
      error = 'The plan could not be added.';
    } finally {
      submitting = false;
    }
  }
</script>

<div data-testid="person-plans">
  <ul>
    {#each shown as pl (pl.id)}
      <li data-testid="plan-row-{pl.id}">
        <span data-testid="plan-amount-shown">{figure(pl.amount)}</span> from <span data-testid="plan-start">{pl.start}</span>
        {#if pl.day !== null}
          monthly on day <span data-testid="plan-day">{pl.day}</span>
        {:else}
          every <span data-testid="plan-every">{pl.every}</span> days
        {/if}
        to <span data-testid="plan-end">{pl.end}</span>;
        made <span data-testid="plan-generated">{pl.generated}</span>;
        next <span data-testid="plan-next-dates">{nextDates(pl, shownToday()).join(', ')}</span>;
        paused <span data-testid="plan-paused">{pl.paused ? 'yes' : 'no'}</span>
        <button type="button" data-testid="plan-pause" onclick={() => togglePause(pl.id, true)}>Pause</button>
        <button type="button" data-testid="plan-resume" onclick={() => togglePause(pl.id, false)}>Resume</button>
        <label>New amount <input data-testid="plan-amount" bind:value={newAmounts[pl.id]}
          oninput={() => (rowErrors[pl.id] = '')} /></label>
        <button type="button" data-testid="plan-amount-save" onclick={() => saveAmount(pl.id)}>Save amount</button>
        <ul data-testid="plan-changes">
          {#each pl.changes as ch, i (i)}
            <li data-testid="plan-change-line">{ch.date} amount={ch.amount}</li>
          {/each}
        </ul>
        {#if rowErrors[pl.id]}<p data-testid="plan-error" role="alert">{rowErrors[pl.id]}</p>{/if}
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={submit}>
    <label>Plan amount <input data-testid="plan-form-amount" bind:value={amount} oninput={() => (error = '')} /></label>
    <label>Start <input type="date" data-testid="plan-form-start" bind:value={start} oninput={() => (error = '')} /></label>
    <label>Every (days) <input data-testid="plan-form-every" bind:value={every} oninput={() => (error = '')} /></label>
    <label>Or monthly on day <input data-testid="plan-form-day" bind:value={day} oninput={() => (error = '')} /></label>
    <label>On sheet (a descendant; blank: this sheet) <input data-testid="plan-form-sheet" bind:value={target} oninput={() => (error = '')} /></label>
    <label>End <input type="date" data-testid="plan-form-end" bind:value={end} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="plan-form-submit">Add plan</button>
    {#if error}<p data-testid="plan-error" role="alert">{error}</p>{/if}
  </form>
</div>
