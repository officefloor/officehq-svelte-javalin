<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { addPlan, changePlanAmount, plansOf, setPlanPaused } from '../plans.svelte';
  import { session } from '../session.svelte';

  let { personId }: { personId: number } = $props();

  const list = $derived(plansOf(personId));
  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let end = $state('');
  let sheet = $state('');
  let planError = $state('');
  let submitting = false;
  /** Each plan row's own error, by plan id. */
  let rowErrors: Record<number, string> = $state({});
  /** Each plan row's amount entry, by plan id. */
  let newAmounts: Record<number, string> = $state({});

  // Every load of a sheet starts with a clean form.
  $effect(() => {
    void session.loadCount;
    amount = start = every = day = end = sheet = '';
    planError = '';
    rowErrors = {};
    newAmounts = {};
  });

  async function saveAmount(planId: number): Promise<void> {
    rowErrors[planId] = '';
    const value = (newAmounts[planId] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(value)) {
      rowErrors[planId] = 'Give the amount as a figure with up to two decimals.';
      return;
    }
    try {
      await changePlanAmount(planId, value);
      newAmounts[planId] = '';
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      rowErrors[planId] = message ? `Could not change the amount: ${message}.` : 'Could not change the amount.';
    }
  }

  async function pause(planId: number, on: boolean): Promise<void> {
    rowErrors[planId] = '';
    try {
      await setPlanPaused(planId, on);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      const what = on ? 'pause' : 'resume';
      rowErrors[planId] = message ? `Could not ${what} the plan: ${message}.` : `Could not ${what} the plan.`;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    planError = '';
    if (!/^\d+(\.\d{1,2})?$/.test(amount.trim())) {
      planError = 'Give the amount as a figure with up to two decimals.';
      return;
    }
    if (every.trim() && day.trim()) {
      planError = 'Give either every N days or a day of the month, not both.';
      return;
    }
    if (day.trim()) {
      if (!/^\d{1,2}$/.test(day.trim()) || Number(day.trim()) < 1 || Number(day.trim()) > 31) {
        planError = 'The day of the month must be a whole number from 1 to 31.';
        return;
      }
    } else if (!/^\d+$/.test(every.trim()) || Number(every.trim()) < 1) {
      planError = 'Every must be a whole number of days, at least 1.';
      return;
    }
    if (start.trim() && end.trim() && end.trim() < start.trim()) {
      planError = 'The end must not be before the start.';
      return;
    }
    submitting = true;
    try {
      await addPlan(personId, { amount: amount.trim(), start: start.trim(), every: every.trim(), day: day.trim(), end: end.trim(), sheet: sheet.trim() });
      amount = start = every = day = end = sheet = '';
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      planError = message ? `Could not add the plan: ${message}.` : 'Could not add the plan.';
    } finally {
      submitting = false;
    }
  }
</script>

<div class="plans">
  <ul data-testid="plans-list">
    {#each list as plan (plan.id)}
      <li data-testid="plan-row-{plan.id}">
        Plan <span data-testid="plan-amount-shown">{fig(plan.amount)}</span>
        from <span data-testid="plan-start">{plan.start}</span>
        {#if plan.day != null}
          monthly on day <span data-testid="plan-day">{plan.day}</span>
        {:else}
          every <span data-testid="plan-every">{plan.every}</span> days
        {/if}
        to <span data-testid="plan-end">{plan.end}</span>;
        {#if plan.sheet}on sheet <span data-testid="plan-sheet">{plan.sheet}</span>;{/if}
        made <span data-testid="plan-generated">{plan.generated}</span>;
        next <span data-testid="plan-next-dates">{plan.nextDates.join(', ')}</span>;
        paused <span data-testid="plan-paused">{plan.paused ? 'yes' : 'no'}</span>
        <button type="button" data-testid="plan-pause" onclick={() => pause(plan.id, true)}>Pause</button>
        <button type="button" data-testid="plan-resume" onclick={() => pause(plan.id, false)}>Resume</button>
        <input data-testid="plan-amount" aria-label="New amount" bind:value={newAmounts[plan.id]}
          oninput={() => (rowErrors[plan.id] = '')} />
        <button type="button" data-testid="plan-amount-save" onclick={() => saveAmount(plan.id)}>Save amount</button>
        <ul data-testid="plan-changes">
          {#each plan.changes ?? [] as ch, i (i)}
            <li data-testid="plan-change-line">{ch.date} amount={ch.amount}</li>
          {/each}
        </ul>
        {#if rowErrors[plan.id]}<p data-testid="plan-error" role="alert">{rowErrors[plan.id]}</p>{/if}
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={submit} oninput={() => (planError = '')}>
    <label>Plan amount <input data-testid="plan-form-amount" bind:value={amount} /></label>
    <label>Start <input data-testid="plan-form-start" placeholder="yyyy-mm-dd" bind:value={start} /></label>
    <label>Every (days) <input data-testid="plan-form-every" bind:value={every} /></label>
    <label>Or day of month <input data-testid="plan-form-day" bind:value={day} /></label>
    <label>Sheet (a descendant, optional) <input data-testid="plan-form-sheet" bind:value={sheet} /></label>
    <label>End <input data-testid="plan-form-end" placeholder="yyyy-mm-dd" bind:value={end} /></label>
    <button type="submit" data-testid="plan-form-submit">Add plan</button>
    {#if planError}<p data-testid="plan-error" role="alert">{planError}</p>{/if}
  </form>
</div>
