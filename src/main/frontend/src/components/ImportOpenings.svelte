<script lang="ts">
  import { importOpenings } from '../openings.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let done = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    done = '';
    if (text.trim() === '') {
      error = 'Paste at least one line of name,period,amount.';
      return;
    }
    saving = true;
    try {
      done = String(await importOpenings(sheet, text));
    } catch {
      error = 'Could not paste those opening balances: every line needs a person and a period on the sheet and an amount of two decimals, 0.00 or more.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="opening-import-form" onsubmit={submit}>
  <h4>Opening balances</h4>
  <label>
    Lines of name,period,amount
    <textarea data-testid="opening-import" rows="3" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="opening-import-submit" disabled={saving}>Add opening balances</button>
  <span>Went through <strong data-testid="opening-import-done">{done}</strong></span>
  {#if error}<p data-testid="opening-error" role="alert">{error}</p>{/if}
</form>
