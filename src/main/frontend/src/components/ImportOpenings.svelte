<script lang="ts">
  import { importOpenings } from '../periods.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let done = $state<number | null>(null);
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    done = null;
    saving = true;
    try {
      done = await importOpenings(sheet, text);
      text = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="opening-form" onsubmit={submit}>
  <label>
    Opening balances (name,period,amount per line)
    <textarea data-testid="opening-import" rows="3" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="opening-import-submit" disabled={saving}>Import openings</button>
  {#if done !== null}<span>Imported <strong data-testid="opening-import-done">{done}</strong></span>{/if}
  {#if error}<p role="alert" data-testid="opening-error">{error}</p>{/if}
</form>
