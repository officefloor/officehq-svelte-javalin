<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { addPlan, setPlanAmount, setPlanPaused, type Plan } from '../api/plans';

  // One person's plans and the form that adds one, on their row.
  let {
    sheetId,
    personId,
    plans,
    onadded,
    onplans,
    onamount,
  }: {
    sheetId: string;
    personId: number;
    /** The person's plans, in the order added. */
    plans: Plan[];
    onadded: (plan: Plan) => void;
    /** Every plan on the sheet, as a pause or resume left them. */
    onplans: (plans: Plan[]) => void;
    /** A plan's amount changed, and with it the amounts of its DRAFT claims. */
    onamount: () => void;
  } = $props();

  /** Each plan's pause/resume refusal, by plan id. */
  let rowErrors = $state<Record<number, string>>({});
  let busy = $state<number | null>(null);

  async function setPaused(plan: Plan, paused: boolean): Promise<void> {
    if (busy !== null) return;
    rowErrors[plan.id] = '';
    busy = plan.id;
    try {
      onplans(await setPlanPaused(sheetId, plan.id, paused));
    } catch (e) {
      rowErrors[plan.id] =
        e instanceof HttpError && e.status === 409
          ? paused
            ? 'This plan is already paused.'
            : 'This plan is not paused.'
          : paused
            ? 'Could not pause this plan.'
            : 'Could not resume this plan.';
    } finally {
      busy = null;
    }
  }

  /** Each plan's new-amount entry, by plan id. */
  let newAmounts = $state<Record<number, string>>({});

  async function saveAmount(plan: Plan): Promise<void> {
    if (busy !== null) return;
    rowErrors[plan.id] = '';
    const value = (newAmounts[plan.id] ?? '').trim();
    if (!AMOUNT.test(value)) {
      rowErrors[plan.id] = 'An amount is 0.00 or more, with at most two decimals.';
      return;
    }
    busy = plan.id;
    try {
      onplans(await setPlanAmount(sheetId, plan.id, value));
      newAmounts[plan.id] = '';
      onamount();
    } catch (e) {
      rowErrors[plan.id] =
        e instanceof HttpError && e.status === 400
          ? 'An amount is 0.00 or more, with at most two decimals.'
          : 'Could not change this plan\'s amount.';
    } finally {
      busy = null;
    }
  }

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let end = $state('');
  let planSheet = $state('');
  let error = $state('');
  let saving = $state(false);

  /** A whole number of days, at least 1. */
  const EVERY = /^\d+$/;
  const AMOUNT = /^\d+(\.\d{1,2})?$/;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    if (!AMOUNT.test(amount.trim())) {
      error = 'An amount is 0.00 or more, with at most two decimals.';
      return;
    }
    if (start.trim() === '' || end.trim() === '') {
      error = 'A plan needs a start and an end date.';
      return;
    }
    if (day.trim() !== '') {
      if (every.trim() !== '') {
        error = 'A plan runs either every N days or monthly on a day, not both.';
        return;
      }
      if (!EVERY.test(day.trim()) || Number(day.trim()) < 1 || Number(day.trim()) > 31) {
        error = 'The day of the month is a whole number from 1 to 31.';
        return;
      }
    } else if (!EVERY.test(every.trim()) || Number(every.trim()) < 1) {
      error = 'Every is a whole number of days, at least 1.';
      return;
    }
    if (end.trim() < start.trim()) {
      error = 'The end cannot be before the start.';
      return;
    }
    saving = true;
    try {
      onadded(await addPlan(sheetId, personId, { amount, start, every, day, end, sheet: planSheet.trim() }));
      amount = '';
      start = '';
      every = '';
      day = '';
      end = '';
      planSheet = '';
    } catch (e) {
      error =
        e instanceof HttpError && e.status === 400
          ? 'Check the plan: an amount of 0.00 or more (two decimals at most), every 1 day or more or a day of the month from 1 to 31, an end on or after the start, and a sheet (if any) that descends from this one.'
          : 'Could not add this plan.';
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="person-plans">
  {#if plans.length > 0}
    <ul>
      {#each plans as plan (plan.id)}
        <li data-testid="plan-row-{plan.id}">
          <span data-testid="plan-amount-shown">{fig(plan.amount)}</span>
          {#if plan.day !== null}
            monthly on day <span data-testid="plan-day">{plan.day}</span>
          {:else}
            every <span data-testid="plan-every">{plan.every}</span> days
          {/if}
          from <span data-testid="plan-start">{plan.start}</span>
          to <span data-testid="plan-end">{plan.end}</span>,
          {#if plan.sheet}on sheet <span data-testid="plan-sheet">{plan.sheet}</span>,{/if}
          made <span data-testid="plan-generated">{plan.generated}</span>;
          next <span data-testid="plan-next-dates">{plan.nextDates.join(', ')}</span>;
          paused <span data-testid="plan-paused">{plan.paused ? 'yes' : 'no'}</span>
          <button type="button" data-testid="plan-pause" disabled={busy === plan.id}
            onclick={() => setPaused(plan, true)}>Pause</button>
          <button type="button" data-testid="plan-resume" disabled={busy === plan.id}
            onclick={() => setPaused(plan, false)}>Resume</button>
          <input data-testid="plan-amount" placeholder="New amount" bind:value={newAmounts[plan.id]}
            oninput={() => (rowErrors[plan.id] = '')} />
          <button type="button" data-testid="plan-amount-save" disabled={busy === plan.id}
            onclick={() => saveAmount(plan)}>Save amount</button>
          {#if plan.changes.length > 0}
            <ul>
              {#each plan.changes as line, i (i)}
                <li data-testid="plan-change-line">{line}</li>
              {/each}
            </ul>
          {/if}
          {#if rowErrors[plan.id]}
            <p role="alert" data-testid="plan-error">{rowErrors[plan.id]}</p>
          {/if}
        </li>
      {/each}
    </ul>
  {/if}
  <form onsubmit={submit}>
    <input data-testid="plan-form-amount" placeholder="Amount" bind:value={amount} oninput={() => (error = '')} />
    <input type="date" data-testid="plan-form-start" bind:value={start} oninput={() => (error = '')} />
    <input data-testid="plan-form-every" placeholder="Every N days" bind:value={every} oninput={() => (error = '')} />
    <input data-testid="plan-form-day" placeholder="or day of month" bind:value={day} oninput={() => (error = '')} />
    <input type="date" data-testid="plan-form-end" bind:value={end} oninput={() => (error = '')} />
    <input data-testid="plan-form-sheet" placeholder="Descendant sheet (optional)" bind:value={planSheet}
      oninput={() => (error = '')} />
    <button type="submit" data-testid="plan-form-submit" disabled={saving}>Add plan</button>
  </form>
  {#if error}
    <p role="alert" data-testid="plan-error">{error}</p>
  {/if}
</div>
