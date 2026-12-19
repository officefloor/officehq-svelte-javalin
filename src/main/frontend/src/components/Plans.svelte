<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { session } from '../state/session.svelte';
  import { AMOUNT } from '../api/claims';
  import { DATE } from '../api/rates';
  import { addPlan, changePlanAmount, pausePlan, resumePlan, type Plan } from '../api/plans';

  let { personId, plans, onchange }: {
    personId: number;
    /** This person's plans, in the order they were added. */
    plans: Plan[];
    /** Called with the sheet's plans as the server now has them. */
    onchange: (plans: Plan[]) => void;
  } = $props();

  const sheet = session.sheet;

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let end = $state('');
  let targetSheet = $state('');
  let error = $state('');
  let saving = $state(false);
  /** The refusal of the last pause or resume, by plan id. */
  let rowErrors: Record<number, string> = $state({});
  let busy = $state(false);
  /** The amount typed into each plan's amount entry, by plan id. */
  let newAmounts: Record<number, string> = $state({});

  async function saveAmount(pl: Plan): Promise<void> {
    if (busy) return;
    rowErrors = { ...rowErrors, [pl.id]: '' };
    const value = (newAmounts[pl.id] ?? '').trim();
    if (!AMOUNT.test(value)) {
      rowErrors = { ...rowErrors, [pl.id]: 'The amount must be a number of 0.00 or more, with up to two decimals.' };
      return;
    }
    busy = true;
    try {
      onchange(await changePlanAmount(sheet, pl.id, value));
      newAmounts = { ...newAmounts, [pl.id]: '' };
    } catch {
      rowErrors = { ...rowErrors, [pl.id]: 'Could not change this plan\'s amount.' };
    } finally {
      busy = false;
    }
  }

  async function setPaused(pl: Plan, pause: boolean): Promise<void> {
    if (busy) return;
    rowErrors = { ...rowErrors, [pl.id]: '' };
    busy = true;
    try {
      onchange(await (pause ? pausePlan(sheet, pl.id) : resumePlan(sheet, pl.id)));
    } catch {
      rowErrors = { ...rowErrors, [pl.id]: pause ? 'Could not pause this plan.' : 'Could not resume this plan.' };
    } finally {
      busy = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const input = { amount: amount.trim(), start: start.trim(), every: every.trim(), day: day.trim(), end: end.trim(), sheet: targetSheet.trim() };
    if (!AMOUNT.test(input.amount)) {
      error = 'The amount must be a number of 0.00 or more, with up to two decimals.';
      return;
    }
    if (!DATE.test(input.start) || !DATE.test(input.end)) {
      error = 'Type a start and an end date (YYYY-MM-DD).';
      return;
    }
    if (input.day !== '') {
      if (input.every !== '') {
        error = 'A plan runs either every N days or on a day of the month, not both.';
        return;
      }
      if (!/^\d{1,2}$/.test(input.day) || Number(input.day) < 1 || Number(input.day) > 31) {
        error = 'The day of the month must be a whole number from 1 to 31.';
        return;
      }
    } else if (!/^\d+$/.test(input.every) || Number(input.every) < 1) {
      error = 'Every must be a whole number of days, at least 1.';
      return;
    }
    if (input.end < input.start) {
      error = 'A plan cannot end before it starts.';
      return;
    }
    saving = true;
    try {
      onchange(await addPlan(sheet, personId, input));
      amount = '';
      start = '';
      every = '';
      day = '';
      end = '';
      targetSheet = '';
    } catch {
      error = 'Could not add this plan.';
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="plans">
  <ul data-testid="plan-list">
    {#each plans as pl (pl.id)}
      <li data-testid="plan-row-{pl.id}">
        Plan <span data-testid="plan-amount-shown">{fig(pl.amount)}</span>
        from <span data-testid="plan-start">{pl.start}</span>
        {#if pl.day !== null}
          monthly on day <span data-testid="plan-day">{pl.day}</span>
        {:else}
          every <span data-testid="plan-every">{pl.every}</span> days
        {/if}
        to <span data-testid="plan-end">{pl.end}</span>,
        {#if pl.sheet}on sheet <span data-testid="plan-sheet">{pl.sheet}</span>,{/if}
        made <span data-testid="plan-generated">{pl.generated}</span>;
        next <span data-testid="plan-next-dates">{pl.nextDates}</span>;
        paused <span data-testid="plan-paused">{pl.paused ? 'yes' : 'no'}</span>
        <button type="button" data-testid="plan-pause" disabled={busy} onclick={() => setPaused(pl, true)}>Pause</button>
        <button type="button" data-testid="plan-resume" disabled={busy} onclick={() => setPaused(pl, false)}>Resume</button>
        <label>
          New amount
          <input
            data-testid="plan-amount"
            inputmode="decimal"
            value={newAmounts[pl.id] ?? ''}
            oninput={(e) => {
              newAmounts = { ...newAmounts, [pl.id]: e.currentTarget.value };
              rowErrors = { ...rowErrors, [pl.id]: '' };
            }}
          />
        </label>
        <button type="button" data-testid="plan-amount-save" disabled={busy} onclick={() => saveAmount(pl)}>Save amount</button>
        {#if pl.changes.length > 0}
          <ul data-testid="plan-changes">
            {#each pl.changes as ch, i (i)}
              <li data-testid="plan-change-line">{ch.date} amount={ch.amount}</li>
            {/each}
          </ul>
        {/if}
        {#if rowErrors[pl.id]}<p data-testid="plan-error" role="alert">{rowErrors[pl.id]}</p>{/if}
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Plan amount
      <input data-testid="plan-form-amount" inputmode="decimal" bind:value={amount} />
    </label>
    <label>
      Start
      <input type="date" data-testid="plan-form-start" bind:value={start} />
    </label>
    <label>
      Every (days)
      <input data-testid="plan-form-every" inputmode="numeric" bind:value={every} />
    </label>
    <label>
      Or monthly on day
      <input data-testid="plan-form-day" inputmode="numeric" bind:value={day} />
    </label>
    <label>
      End
      <input type="date" data-testid="plan-form-end" bind:value={end} />
    </label>
    <label>
      On sheet (a descendant, optional)
      <input data-testid="plan-form-sheet" bind:value={targetSheet} />
    </label>
    <button type="submit" data-testid="plan-form-submit" disabled={saving}>Add plan</button>
    {#if error}<p data-testid="plan-error" role="alert">{error}</p>{/if}
  </form>
</div>
