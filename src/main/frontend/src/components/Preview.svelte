<script lang="ts">
  import { session } from '../state/session.svelte';

  let date = $state('');
  let error = $state('');

  function submit(event: SubmitEvent): void {
    event.preventDefault();
    const wanted = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(wanted)) {
      error = 'Type a date (YYYY-MM-DD).';
      return;
    }
    error = '';
    session.preview = wanted;
  }

  function clear(): void {
    error = '';
    session.preview = '';
  }
</script>

<form data-testid="preview-form" onsubmit={submit}>
  <p>Preview: <span data-testid="sheet-preview">{session.preview}</span></p>
  <label>
    Preview as if today were
    <input type="date" data-testid="preview-date" bind:value={date} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="preview-set">Set</button>
  <button type="button" data-testid="preview-clear" onclick={clear}>Clear</button>
  {#if error}<p data-testid="preview-error" role="alert">{error}</p>{/if}
</form>
