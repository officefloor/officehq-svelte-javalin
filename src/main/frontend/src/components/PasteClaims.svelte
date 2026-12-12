<script lang="ts">
  import { pasteClaims } from '../state/claims.svelte';

  let text = $state('');
  let error = $state('');
  // The last paste's count; cleared while the next one runs.
  let added = $state<number | null>(null);
  // A paste waiting for its answer: another paste meanwhile is ignored, so it adds its claims once.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    added = null;
    if (!text.trim()) {
      error = 'Paste lines of name,amount,date,note.';
      return;
    }
    busy = true;
    try {
      added = await pasteClaims(text);
      text = '';
    } catch {
      error = 'Could not open the pasted claims: check every line.';
    } finally {
      busy = false;
    }
  }
</script>

<form data-testid="paste-form" onsubmit={submit}>
  <label>
    Paste claims (name,amount,date,note — one per line)
    <textarea data-testid="paste-claims" rows="4" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="paste-submit">Open pasted claims</button>
  {#if added !== null}<span>Lines through <strong data-testid="paste-added">{added}</strong></span>{/if}
  {#if error}<p data-testid="paste-error" role="alert">{error}</p>{/if}
</form>
