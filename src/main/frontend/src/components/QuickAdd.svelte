<script lang="ts">
  import { quickAdd } from '../people.svelte';
  import { validAmount } from '../claims.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let amount = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing
    error = '';
    if (name.trim() === '') {
      error = 'Quick-add needs a name.';
      return;
    }
    if (!validAmount(amount)) {
      error = 'The amount must be a number 0.00 or more with up to two decimals.';
      return;
    }
    saving = true;
    try {
      await quickAdd(sheet, name, amount);
      name = '';
      amount = '';
    } catch {
      error = 'Could not quick-add that claim.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="quick-add" onsubmit={submit}>
  <h4>Quick add</h4>
  <label>
    Name
    <input data-testid="quick-name" bind:value={name} oninput={() => (error = '')} />
  </label>
  <label>
    Amount
    <input data-testid="quick-amount" bind:value={amount} inputmode="decimal" oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="quick-submit" disabled={saving}>Add draft claim</button>
  {#if error}<p data-testid="quick-error" role="alert">{error}</p>{/if}
</form>
