<script lang="ts">
  import { addPlan, plansOf } from '../plans.svelte';
  import type { Person } from '../people.svelte';

  let { sheet, person }: { sheet: string; person: Person } = $props();

  let amount = $state('');
  let start = $state('');
  let every = $state('');
  let end = $state('');
  let error = $state('');
  let adding = $state(false);

  let list = $derived(plansOf(person.id));

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (adding) return; // a second submit before the first has answered
    error = '';
    adding = true;
    try {
      await addPlan(sheet, person.id, { amount, start, every, end });
      amount = '';
      start = '';
      every = '';
      end = '';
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
        plan <span data-testid="plan-amount-shown">{pl.amount}</span>
        from <span data-testid="plan-start">{pl.start}</span>
        every <span data-testid="plan-every">{pl.every}</span> days
        to <span data-testid="plan-end">{pl.end}</span>,
        made <span data-testid="plan-generated">{pl.generated}</span>
      </li>
    {/each}
  </ul>
  <form data-testid="plan-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>Plan amount <input data-testid="plan-form-amount" bind:value={amount} /></label>
    <label>start <input data-testid="plan-form-start" placeholder="YYYY-MM-DD (blank: today)" bind:value={start} /></label>
    <label>every <input data-testid="plan-form-every" bind:value={every} /> days</label>
    <label>end <input data-testid="plan-form-end" placeholder="YYYY-MM-DD" bind:value={end} /></label>
    <button type="submit" data-testid="plan-form-submit" disabled={adding}>Add plan</button>
    {#if error}<p role="alert" data-testid="plan-error">{error}</p>{/if}
  </form>
</div>
