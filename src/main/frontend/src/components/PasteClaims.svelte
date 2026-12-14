<script lang="ts">
  import { pasteClaims } from '../claims.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let added = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    added = '';
    if (text.trim() === '') {
      error = 'Paste at least one line of name,amount,date,note.';
      return;
    }
    saving = true;
    try {
      await pasteClaims(sheet, text, (n) => (added = String(n)));
    } catch {
      error = 'Could not paste those claims: every line needs a person on the sheet and a valid claim that can be opened.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="paste-form" onsubmit={submit}>
  <h4>Paste claims</h4>
  <label>
    Lines of name,amount,date,note
    <textarea data-testid="paste-claims" rows="4" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="paste-submit" disabled={saving}>Add and open claims</button>
  <span>Went through <strong data-testid="paste-added">{added}</strong></span>
  {#if error}<p data-testid="paste-error" role="alert">{error}</p>{/if}
</form>
