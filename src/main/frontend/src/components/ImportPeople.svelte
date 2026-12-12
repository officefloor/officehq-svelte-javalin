<script lang="ts">
  import { importPeople } from '../state/people.svelte';

  let text = $state('');
  let error = $state('');
  // The last import's counts; cleared while the next one runs.
  let result = $state<{ added: number; updated: number } | null>(null);
  // An import waiting for its answer: another meanwhile is ignored, so it adds its people once.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    result = null;
    if (!text.trim()) {
      error = 'Paste lines of name,grade,terms,contact.';
      return;
    }
    busy = true;
    try {
      result = await importPeople(text);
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
  {#if result !== null}
    <span>Added <strong data-testid="import-added">{result.added}</strong>, updated
      <strong data-testid="import-updated">{result.updated}</strong></span>
  {/if}
  {#if error}<p data-testid="import-error" role="alert">{error}</p>{/if}
</form>
