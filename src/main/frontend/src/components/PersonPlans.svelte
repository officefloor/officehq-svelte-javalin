<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import { HttpError } from '../api/http';
  import { plansOf, addPlan, setPlanPaused, setPlanAmount } from '../state/plans.svelte';
  import type { Person } from '../state/people.svelte';

  let { person }: { person: Person } = $props();

  const AMOUNT = /^(\d+(\.\d{1,2})?|\.\d{1,2})$/;
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let day = $state('');
  let sheet = $state('');
  let end = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one plan.
  let busy = false;

  const list = $derived(plansOf(person.id));

  // The error of the last pause/resume, per plan; cleared when the next one on that plan is taken.
  let rowErrors = $state<Record<number, string>>({});
  let rowBusy = false;

  async function togglePause(planId: number, on: boolean): Promise<void> {
    if (rowBusy) return;
    delete rowErrors[planId];
    rowBusy = true;
    try {
      await setPlanPaused(planId, on);
    } catch (err) {
      const title = err instanceof HttpError ? (err.body as { title?: string } | null)?.title : undefined;
      rowErrors[planId] = `Could not ${on ? 'pause' : 'resume'} the plan${title ? `: ${title}` : '.'}`;
    } finally {
      rowBusy = false;
    }
  }

  // The amount typed into each plan's change entry.
  let newAmounts = $state<Record<number, string>>({});

  async function changeAmount(planId: number): Promise<void> {
    if (rowBusy) return;
    delete rowErrors[planId];
    const a = (newAmounts[planId] ?? '').trim();
    if (!AMOUNT.test(a)) {
      rowErrors[planId] = 'Type an amount of 0 or more with up to two decimals.';
      return;
    }
    rowBusy = true;
    try {
      await setPlanAmount(planId, a);
      newAmounts[planId] = '';
    } catch (err) {
      const title = err instanceof HttpError ? (err.body as { title?: string } | null)?.title : undefined;
      rowErrors[planId] = `Could not change the plan's amount${title ? `: ${title}` : '.'}`;
    } finally {
      rowBusy = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const a = amount.trim();
    const s = start.trim();
    const n = every.trim();
    const m = day.trim();
    const e = end.trim();
    if (!AMOUNT.test(a)) {
      error = 'Type an amount of 0 or more with up to two decimals.';
      return;
    }
    if (n && m) {
      error = 'Give either every N days or a day of the month, not both.';
      return;
    }
    if (m) {
      if (!/^\d+$/.test(m) || Number(m) < 1 || Number(m) > 31) {
        error = 'The day of the month must be a whole number from 1 to 31.';
        return;
      }
    } else if (!/^\d+$/.test(n) || Number(n) < 1) {
      error = 'Every must be a whole number of days, at least 1.';
      return;
    }
    if ((s && !DATE.test(s)) || (e && !DATE.test(e))) {
      error = 'Type dates as yyyy-mm-dd.';
      return;
    }
    if (s && e && e < s) {
      error = 'The end must not be before the start.';
      return;
    }
    busy = true;
    try {
      await addPlan(person.id, { amount: a, start: s, every: n, day: m, end: e, sheet: sheet.trim() });
      amount = '';
      start = '';
      every = '';
      day = '';
      sheet = '';
      end = '';
    } catch (err) {
      const title = err instanceof HttpError ? (err.body as { title?: string } | null)?.title : undefined;
      error = `Could not add the plan${title ? `: ${title}` : '.'}`;
    } finally {
      busy = false;
    }
  }
</script>

<div data-testid="person-plans">
  <table>
    <tbody>
      {#each list as plan (plan.id)}
        <tr data-testid="plan-row-{plan.id}">
          <td data-testid="plan-amount-shown">{figure(plan.amount)}</td>
          <td>from <span data-testid="plan-start">{plan.start}</span></td>
          {#if plan.day !== null}
            <td>monthly on day <span data-testid="plan-day">{plan.day}</span></td>
          {:else}
            <td>every <span data-testid="plan-every">{plan.every}</span> days</td>
          {/if}
          <td>to <span data-testid="plan-end">{plan.end}</span></td>
          {#if plan.sheet}<td>on <span data-testid="plan-sheet">{plan.sheet}</span></td>{/if}
          <td>made <span data-testid="plan-generated">{plan.generated}</span></td>
          <td>next <span data-testid="plan-next-dates">{plan.next.join(', ')}</span></td>
          <td>paused <span data-testid="plan-paused">{plan.paused ? 'yes' : 'no'}</span></td>
          <td>
            <button type="button" data-testid="plan-pause" onclick={() => togglePause(plan.id, true)}>Pause</button>
            <button type="button" data-testid="plan-resume" onclick={() => togglePause(plan.id, false)}>Resume</button>
            <input
              data-testid="plan-amount"
              aria-label="New plan amount"
              inputmode="decimal"
              bind:value={newAmounts[plan.id]}
              oninput={() => delete rowErrors[plan.id]}
            />
            <button type="button" data-testid="plan-amount-save" onclick={() => changeAmount(plan.id)}>Save amount</button>
            <ul>
              {#each plan.changes as change, i (i)}
                <li data-testid="plan-change-line">{change.date} amount={change.amount}</li>
              {/each}
            </ul>
            {#if rowErrors[plan.id]}<p data-testid="plan-error" role="alert">{rowErrors[plan.id]}</p>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
  <form data-testid="plan-form" onsubmit={submit}>
    <input data-testid="plan-form-amount" aria-label="Plan amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} />
    <input type="date" data-testid="plan-form-start" aria-label="Plan start" bind:value={start} oninput={() => (error = '')} />
    <input data-testid="plan-form-every" aria-label="Every N days" inputmode="numeric" bind:value={every} oninput={() => (error = '')} />
    <input data-testid="plan-form-day" aria-label="Or monthly on day" placeholder="or day of month" inputmode="numeric" bind:value={day} oninput={() => (error = '')} />
    <input data-testid="plan-form-sheet" aria-label="Plan sheet" placeholder="or descendant sheet" bind:value={sheet} oninput={() => (error = '')} />
    <input type="date" data-testid="plan-form-end" aria-label="Plan end" bind:value={end} oninput={() => (error = '')} />
    <button type="submit" data-testid="plan-form-submit">Add plan</button>
    {#if error}<p data-testid="plan-error" role="alert">{error}</p>{/if}
  </form>
</div>
