<script lang="ts">
  import { importPeople } from '../state/people.svelte';

  let text = $state('');
  let error = $state('');
  // The last import's count; cleared while the next one runs.
  let added = $state<number | null>(null);
  // An import waiting for its answer: another meanwhile is ignored, so it adds its people once.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    added = null;
    if (!text.trim()) {
      error = 'Paste lines of name,grade,terms,contact.';
      return;
    }
    busy = true;
    try {
      added = await importPeople(text);
      text = '';
    } catch {
      error = 'Could not import the people: check every line.';
    } finally {
      busy = false;
    }
  }
</script>

<form data-testid="import-form" onsubmit={submit}>
  <label>
    Import people (name,grade,terms,contact — one per line)
    <textarea data-testid="import-people" rows="4" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="import-submit">Import people</button>
  {#if added !== null}<span>Added <strong data-testid="import-added">{added}</strong></span>{/if}
  {#if error}<p data-testid="import-error" role="alert">{error}</p>{/if}
</form>
