<script lang="ts">
  import { fig } from '../locale.svelte';
  import { addPlan, nextDates, plansOf, setPlanAmount, setPlanPaused } from '../plans.svelte';

  let { sheet, personId }: { sheet: string; personId: number } = $props();

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let end = $state('');
  let target = $state('');
  let error = $state('');
  let saving = $state(false);

  const list = $derived(plansOf(personId));

  /** Each plan's own error, by plan id: cleared when its next action is taken. */
  let rowErrors = $state<Record<number, string>>({});
  let busy = $state<Record<number, boolean>>({});

  async function togglePause(planId: number, pause: boolean): Promise<void> {
    if (busy[planId]) return;
    rowErrors[planId] = '';
    busy[planId] = true;
    try {
      await setPlanPaused(sheet, planId, pause);
    } catch {
      rowErrors[planId] = pause ? 'Could not pause the plan.' : 'Could not resume the plan.';
    } finally {
      busy[planId] = false;
    }
  }

  /** Each plan's typed new amount, by plan id. */
  let newAmounts = $state<Record<number, string>>({});

  async function saveAmount(planId: number): Promise<void> {
    if (busy[planId]) return;
    rowErrors[planId] = '';
    const a = (newAmounts[planId] ?? '').trim();
    if (!/^\d+(\.\d{1,2})?$/.test(a)) {
      rowErrors[planId] = 'Type the amount as a number 0.00 or more with up to two decimals.';
      return;
    }
    busy[planId] = true;
    try {
      await setPlanAmount(sheet, planId, a);
      newAmounts[planId] = '';
    } catch {
      rowErrors[planId] = 'Could not change the plan amount.';
    } finally {
      busy[planId] = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    rowErrors = {};
    const a = amount.trim();
    const e = every.trim();
    const d = day.trim();
    const s = start.trim();
    const t = end.trim();
    if (!/^\d+(\.\d{1,2})?$/.test(a)) {
      error = 'Type the amount as a number 0.00 or more with up to two decimals.';
      return;
    }
    if (d !== '') {
      if (e !== '') {
        error = 'Type either every N days or a day of the month, not both.';
        return;
      }
      if (!/^\d+$/.test(d) || Number(d) < 1 || Number(d) > 31) {
        error = 'Type the day of the month as a whole number, 1 to 31.';
        return;
      }
    } else if (!/^\d+$/.test(e) || Number(e) < 1) {
      error = 'Type every as a whole number of days, at least 1.';
      return;
    }
    if (!/^\d{4}-\d{2}-\d{2}$/.test(s) || !/^\d{4}-\d{2}-\d{2}$/.test(t)) {
      error = 'Type the start and end as dates, yyyy-mm-dd.';
      return;
    }
    if (t < s) {
      error = 'The end cannot be before the start.';
      return;
    }
    saving = true;
    try {
      await addPlan(sheet, personId, { amount: a, start: s, every: e, day: d, end: t, sheet: target.trim() });
    } catch {
      error = 'Could not add the plan.';
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="person-plans">
  {#each list as p (p.id)}
    <div data-testid="plan-row-{p.id}">
      <span data-testid="plan-amount-shown">{fig(p.amount)}</span>
      from <span data-testid="plan-start">{p.start}</span>
      {#if p.day !== null}
        monthly on day <span data-testid="plan-day">{p.day}</span>
      {:else}
        every <span data-testid="plan-every">{p.every}</span> days
      {/if}
      to <span data-testid="plan-end">{p.end}</span>,
      {#if p.sheet}on sheet <span data-testid="plan-sheet">{p.sheet}</span>,{/if}
      made <span data-testid="plan-generated">{p.generated}</span>,
      next <span data-testid="plan-next-dates">{nextDates(p).join(', ')}</span>,
      paused <span data-testid="plan-paused">{p.paused ? 'yes' : 'no'}</span>
      <button type="button" data-testid="plan-pause" disabled={busy[p.id]} onclick={() => togglePause(p.id, true)}>Pause</button>
      <button type="button" data-testid="plan-resume" disabled={busy[p.id]} onclick={() => togglePause(p.id, false)}>Resume</button>
      <input data-testid="plan-amount" placeholder="new amount" bind:value={newAmounts[p.id]}
        oninput={() => (rowErrors[p.id] = '')} />
      <button type="button" data-testid="plan-amount-save" disabled={busy[p.id]} onclick={() => saveAmount(p.id)}>Save amount</button>
      {#if p.changes.length > 0}
        <ul data-testid="plan-changes">
          {#each p.changes as ch, i (i)}
            <li data-testid="plan-change-line">{ch.on} amount={ch.amount}</li>
          {/each}
        </ul>
      {/if}
      {#if rowErrors[p.id]}<p data-testid="plan-error" role="alert">{rowErrors[p.id]}</p>{/if}
    </div>
  {/each}
  <form data-testid="plan-form" onsubmit={submit}>
    <input data-testid="plan-form-amount" placeholder="amount" bind:value={amount} oninput={() => (error = '')} />
    <input data-testid="plan-form-start" placeholder="start yyyy-mm-dd" bind:value={start} oninput={() => (error = '')} />
    <input data-testid="plan-form-every" inputmode="numeric" placeholder="every N days" bind:value={every} oninput={() => (error = '')} />
    <input data-testid="plan-form-day" inputmode="numeric" placeholder="or day of month" bind:value={day} oninput={() => (error = '')} />
    <input data-testid="plan-form-end" placeholder="end yyyy-mm-dd" bind:value={end} oninput={() => (error = '')} />
    <input data-testid="plan-form-sheet" placeholder="descendant sheet id (optional)" bind:value={target} oninput={() => (error = '')} />
    <button type="submit" data-testid="plan-form-submit" disabled={saving}>Add plan</button>
    {#if error}<p data-testid="plan-error" role="alert">{error}</p>{/if}
  </form>
</div>
