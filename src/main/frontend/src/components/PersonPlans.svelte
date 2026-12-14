<script lang="ts" module>
  /**
   * A plan: an amount from its start every `every` days, or instead monthly on day `day` of the month,
   * up to its end; `generated` claims made so far; `nextDates` the first five plan dates after the
   * sheet's today and on or before the end, comma and space separated (none while paused). Exactly one of
   * `every` and `day` is set. `paused`: paused and not yet resumed; dates while paused are skipped.
   * `changes`: the amount's changes, oldest first, each as `<date> amount=<amount>`.
   * `sheet`: the descendant sheet whose same-named person gets its claims, or null for this sheet.
   */
  export type Plan = {
    id: number; personId: number; amount: string; start: string;
    every: number | null; day: number | null; end: string; generated: number; nextDates: string; paused: boolean;
    changes: string[]; sheet: string | null;
  };
</script>

<script lang="ts">
  import { figure } from '../money';
  import { HttpError, postJson } from '../api/http';

  let { sheet, personId, plans, onadd, onchange }: {
    sheet: string;
    personId: number;
    /** The person's plans, in the order they were added. */
    plans: Plan[];
    onadd: (plan: Plan) => void;
    /** A plan as stored after a pause or resume. */
    onchange: (plan: Plan) => void;
  } = $props();

  /** Each plan's own error, by plan id. */
  let rowErrors = $state<Record<number, string>>({});
  let busy = $state<Record<number, boolean>>({});

  /** Pause (true) or resume (false) the plan on the sheet's today. */
  async function setPaused(plan: Plan, pause: boolean): Promise<void> {
    if (busy[plan.id]) return;
    rowErrors[plan.id] = '';
    busy[plan.id] = true;
    try {
      const saved = await postJson<Plan>(
        `/api/sheets/${encodeURIComponent(sheet)}/plans/${plan.id}/${pause ? 'pause' : 'resume'}`, {});
      onchange(saved);
    } catch (e) {
      rowErrors[plan.id] = e instanceof HttpError && e.status === 400
        ? (pause ? 'The plan is already paused.' : 'The plan is not paused.')
        : 'The plan could not be changed.';
    } finally {
      busy[plan.id] = false;
    }
  }

  /** Each plan's new-amount entry, by plan id. */
  let newAmounts = $state<Record<number, string>>({});

  /** Change the plan's amount from its entry, on the sheet's today. */
  async function changeAmount(plan: Plan): Promise<void> {
    if (busy[plan.id]) return;
    rowErrors[plan.id] = '';
    busy[plan.id] = true;
    try {
      const saved = await postJson<Plan>(
        `/api/sheets/${encodeURIComponent(sheet)}/plans/${plan.id}/amount`, { amount: newAmounts[plan.id] ?? '' });
      onchange(saved);
      newAmounts[plan.id] = '';
    } catch (e) {
      rowErrors[plan.id] = e instanceof HttpError && e.status === 400
        ? 'An amount is a number with up to two decimals, more than 0.'
        : 'The plan could not be changed.';
    } finally {
      busy[plan.id] = false;
    }
  }

  let amount = $state('');
  /** Blank: the sheet's today. */
  let start = $state('');
  let every = $state('');
  /** Blank: the plan runs every N days instead. */
  let day = $state('');
  let end = $state('');
  /** Blank: this sheet; otherwise one of its descendants. */
  let planSheet = $state('');
  let error = $state('');
  let saving = $state(false);

  /** Add a plan from the form; the stored plan is listed under the person. */
  async function addPlan(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    saving = true;
    try {
      const saved = await postJson<Plan>(
        `/api/sheets/${encodeURIComponent(sheet)}/people/${personId}/plans`, { amount, start, every, day, end, sheet: planSheet });
      onadd(saved);
      amount = '';
      start = '';
      every = '';
      day = '';
      end = '';
      planSheet = '';
    } catch (e) {
      error = e instanceof HttpError && e.status === 400
        ? 'A plan needs an amount (up to two decimals, more than 0), every N days (a whole number, at least 1) or a day of the month (1 to 31), an end on or after its start, and a sheet (if any) that is a descendant of this one.'
        : 'The plan could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<div data-testid="person-plans">
  <ul>
    {#each plans as plan (plan.id)}
      <li data-testid="plan-row-{plan.id}">
        <span data-testid="plan-amount-shown">{figure(plan.amount)}</span> from {plan.start}
        {#if plan.day != null}monthly on day {plan.day}{:else}every {plan.every} days{/if} to {plan.end}{#if plan.sheet} on sheet <span data-testid="plan-sheet">{plan.sheet}</span>{/if};
        made <strong data-testid="plan-generated">{plan.generated}</strong>;
        next <span data-testid="plan-next-dates">{plan.nextDates}</span>;
        paused <span data-testid="plan-paused">{plan.paused ? 'yes' : 'no'}</span>
        <button type="button" data-testid="plan-pause" disabled={busy[plan.id]} onclick={() => setPaused(plan, true)}>Pause</button>
        <button type="button" data-testid="plan-resume" disabled={busy[plan.id]} onclick={() => setPaused(plan, false)}>Resume</button>
        <label>New amount <input data-testid="plan-amount" value={newAmounts[plan.id] ?? ''}
          oninput={(e) => { newAmounts[plan.id] = e.currentTarget.value; rowErrors[plan.id] = ''; }} /></label>
        <button type="button" data-testid="plan-amount-save" disabled={busy[plan.id]} onclick={() => changeAmount(plan)}>Save amount</button>
        <ul>
          {#each plan.changes as change, i (i)}<li data-testid="plan-change-line">{change}</li>{/each}
        </ul>
        {#if rowErrors[plan.id]}<p data-testid="plan-error" role="alert">{rowErrors[plan.id]}</p>{/if}
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={addPlan}>
    <label>Plan amount <input data-testid="plan-form-amount" bind:value={amount} oninput={() => (error = '')} /></label>
    <label>from <input data-testid="plan-form-start" placeholder="YYYY-MM-DD (blank: today)" bind:value={start} oninput={() => (error = '')} /></label>
    <label>every <input data-testid="plan-form-every" placeholder="days" bind:value={every} oninput={() => (error = '')} /></label>
    <label>or monthly on day <input data-testid="plan-form-day" placeholder="1-31" bind:value={day} oninput={() => (error = '')} /></label>
    <label>to <input data-testid="plan-form-end" placeholder="YYYY-MM-DD" bind:value={end} oninput={() => (error = '')} /></label>
    <label>for sheet <input data-testid="plan-form-sheet" placeholder="descendant (blank: this sheet)" bind:value={planSheet} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="plan-form-submit" disabled={saving}>Add plan</button>
    {#if error}<p data-testid="plan-error" role="alert">{error}</p>{/if}
  </form>
</div>
