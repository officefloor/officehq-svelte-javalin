<script lang="ts">
  import { quickAdd } from '../state/people.svelte';
  import { AMOUNT } from '../state/claims.svelte';

  let name = $state('');
  let amount = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one claim.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const trimmedName = name.trim();
    const trimmedAmount = amount.trim();
    if (!trimmedName) {
      error = 'Type a name for the person.';
      return;
    }
    if (!AMOUNT.test(trimmedAmount)) {
      error = 'The amount must be 0.00 or more, with up to two decimals.';
      return;
    }
    busy = true;
    try {
      await quickAdd(trimmedName, trimmedAmount);
      name = '';
      amount = '';
    } catch {
      error = 'Could not quick-add the claim.';
    } finally {
      busy = false;
    }
  }
</script>

<form data-testid="quick-add" onsubmit={submit}>
  <label>
    Name
    <input data-testid="quick-name" bind:value={name} oninput={() => (error = '')} />
  </label>
  <label>
    Amount
    <input data-testid="quick-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="quick-submit">Quick add</button>
  {#if error}<p data-testid="quick-error" role="alert">{error}</p>{/if}
</form>
