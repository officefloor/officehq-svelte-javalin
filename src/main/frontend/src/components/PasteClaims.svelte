<script lang="ts">
  import { pasteClaims } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let added = $state<number | null>(null);
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    added = null;
    saving = true;
    try {
      added = await pasteClaims(sheet, text);
      text = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="paste-form" onsubmit={submit}>
  <label>
    Paste claims (name,amount,date,note per line)
    <textarea data-testid="paste-claims" rows="4" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="paste-submit" disabled={saving}>Add and open pasted claims</button>
  {#if added !== null}<span>Lines through <strong data-testid="paste-added">{added}</strong></span>{/if}
  {#if error}<p role="alert" data-testid="paste-error">{error}</p>{/if}
</form>
