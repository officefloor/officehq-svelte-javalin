<script lang="ts" module>
  /**
   * A plan: an amount from its start every `every` days, or instead monthly on day `day` of the month,
   * up to its end; `generated` claims made so far; `nextDates` the first five plan dates after the
   * sheet's today and on or before the end, comma and space separated. Exactly one of `every` and `day` is set.
   */
  export type Plan = {
    id: number; personId: number; amount: string; start: string;
    every: number | null; day: number | null; end: string; generated: number; nextDates: string;
  };
</script>

<script lang="ts">
  import { figure } from '../money';
  import { HttpError, postJson } from '../api/http';

  let { sheet, personId, plans, onadd }: {
    sheet: string;
    personId: number;
    /** The person's plans, in the order they were added. */
    plans: Plan[];
    onadd: (plan: Plan) => void;
  } = $props();

  let amount = $state('');
  /** Blank: the sheet's today. */
  let start = $state('');
  let every = $state('');
  /** Blank: the plan runs every N days instead. */
  let day = $state('');
  let end = $state('');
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
        `/api/sheets/${encodeURIComponent(sheet)}/people/${personId}/plans`, { amount, start, every, day, end });
      onadd(saved);
      amount = '';
      start = '';
      every = '';
      day = '';
      end = '';
    } catch (e) {
      error = e instanceof HttpError && e.status === 400
        ? 'A plan needs an amount (up to two decimals, more than 0), every N days (a whole number, at least 1) or a day of the month (1 to 31), and an end on or after its start.'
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
        {#if plan.day != null}monthly on day {plan.day}{:else}every {plan.every} days{/if} to {plan.end};
        made <strong data-testid="plan-generated">{plan.generated}</strong>;
        next <span data-testid="plan-next-dates">{plan.nextDates}</span>
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={addPlan}>
    <label>Plan amount <input data-testid="plan-form-amount" bind:value={amount} oninput={() => (error = '')} /></label>
    <label>from <input data-testid="plan-form-start" placeholder="YYYY-MM-DD (blank: today)" bind:value={start} oninput={() => (error = '')} /></label>
    <label>every <input data-testid="plan-form-every" placeholder="days" bind:value={every} oninput={() => (error = '')} /></label>
    <label>or monthly on day <input data-testid="plan-form-day" placeholder="1-31" bind:value={day} oninput={() => (error = '')} /></label>
    <label>to <input data-testid="plan-form-end" placeholder="YYYY-MM-DD" bind:value={end} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="plan-form-submit" disabled={saving}>Add plan</button>
    {#if error}<p data-testid="plan-error" role="alert">{error}</p>{/if}
  </form>
</div>
