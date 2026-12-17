<script lang="ts">
  import { fig } from '../locale.svelte';
  import { addPlan, plansOf, setPlanAmount, setPlanPaused } from '../plans.svelte';
  import type { Person } from '../people.svelte';

  let { sheet, person }: { sheet: string; person: Person } = $props();

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let end = $state('');
  let target = $state('');
  let error = $state('');
  let adding = $state(false);

  let list = $derived(plansOf(person.id));

  // Each plan row's own error, cleared when the next action on that row is taken.
  let rowErrors = $state<Record<number, string>>({});

  async function pause(planId: number, on: boolean): Promise<void> {
    rowErrors[planId] = '';
    try {
      await setPlanPaused(sheet, planId, on);
    } catch (e) {
      rowErrors[planId] = (e as Error).message;
    }
  }

  // Each plan row's new-amount entry.
  let newAmounts = $state<Record<number, string>>({});

  async function saveAmount(planId: number): Promise<void> {
    rowErrors[planId] = '';
    try {
      await setPlanAmount(sheet, planId, newAmounts[planId] ?? '');
      newAmounts[planId] = '';
    } catch (e) {
      rowErrors[planId] = (e as Error).message;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (adding) return; // a second submit before the first has answered
    error = '';
    adding = true;
    try {
      await addPlan(sheet, person.id, { amount, start, every, day, end, sheet: target });
      amount = '';
      start = '';
      every = '';
      day = '';
      end = '';
      target = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      adding = false;
    }
  }
</script>

<div>
  <ul>
    {#each list as pl (pl.id)}
      <li data-testid="plan-row-{pl.id}">
        plan <span data-testid="plan-amount-shown">{fig(pl.amount)}</span>
        from <span data-testid="plan-start">{pl.start}</span>
        {#if pl.day !== null}
          monthly on day <span data-testid="plan-day">{pl.day}</span>
        {:else}
          every <span data-testid="plan-every">{pl.every}</span> days
        {/if}
        to <span data-testid="plan-end">{pl.end}</span>,
        {#if pl.sheet}on sheet <span data-testid="plan-sheet">{pl.sheet}</span>,{/if}
        made <span data-testid="plan-generated">{pl.generated}</span>;
        next <span data-testid="plan-next-dates">{pl.nextDates.join(', ')}</span>;
        paused <span data-testid="plan-paused">{pl.paused ? 'yes' : 'no'}</span>
        <button type="button" data-testid="plan-pause" onclick={() => pause(pl.id, true)}>Pause</button>
        <button type="button" data-testid="plan-resume" onclick={() => pause(pl.id, false)}>Resume</button>
        <label>new amount <input data-testid="plan-amount" bind:value={newAmounts[pl.id]} oninput={() => (rowErrors[pl.id] = '')} /></label>
        <button type="button" data-testid="plan-amount-save" onclick={() => saveAmount(pl.id)}>Save amount</button>
        {#if pl.changes.length > 0}
          <ul>
            {#each pl.changes as ch, i (i)}
              <li data-testid="plan-change-line">{ch.date} amount={ch.amount}</li>
            {/each}
          </ul>
        {/if}
        {#if rowErrors[pl.id]}<p role="alert" data-testid="plan-error">{rowErrors[pl.id]}</p>{/if}
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>Plan amount <input data-testid="plan-form-amount" bind:value={amount} /></label>
    <label>start <input data-testid="plan-form-start" placeholder="YYYY-MM-DD (blank: today)" bind:value={start} /></label>
    <label>every <input data-testid="plan-form-every" bind:value={every} /> days</label>
    <label>or monthly on day <input data-testid="plan-form-day" placeholder="1 to 31" bind:value={day} /></label>
    <label>end <input data-testid="plan-form-end" placeholder="YYYY-MM-DD" bind:value={end} /></label>
    <label>for sheet <input data-testid="plan-form-sheet" placeholder="a descendant sheet id (blank: this sheet)" bind:value={target} /></label>
    <button type="submit" data-testid="plan-form-submit" disabled={adding}>Add plan</button>
    {#if error}<p role="alert" data-testid="plan-error">{error}</p>{/if}
  </form>
</div>
