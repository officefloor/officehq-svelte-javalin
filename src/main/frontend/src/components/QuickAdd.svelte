<script lang="ts">
  import { quickAdd } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let amount = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await quickAdd(sheet, name, amount);
      name = '';
      amount = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="quick-form" onsubmit={submit}>
  <label>Name <input data-testid="quick-name" bind:value={name} oninput={() => (error = '')} /></label>
  <label>Amount <input data-testid="quick-amount" bind:value={amount} oninput={() => (error = '')} /></label>
  <button type="submit" data-testid="quick-submit" disabled={saving}>Quick add</button>
  {#if error}<p role="alert" data-testid="quick-error">{error}</p>{/if}
</form>
