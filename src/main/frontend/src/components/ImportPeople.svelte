<script lang="ts">
  import { importPeople } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let added = $state<number | null>(null);
  let updated = $state<number | null>(null);
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    added = null;
    updated = null;
    saving = true;
    try {
      ({ added, updated } = await importPeople(sheet, text));
      text = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="import-form" onsubmit={submit}>
  <label>
    Import people (name,grade,terms,contact per line)
    <textarea data-testid="import-people" rows="4" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="import-submit" disabled={saving}>Import people</button>
  {#if added !== null}<span>Added <strong data-testid="import-added">{added}</strong></span>{/if}
  {#if updated !== null}<span>Updated <strong data-testid="import-updated">{updated}</strong></span>{/if}
  {#if error}<p role="alert" data-testid="import-error">{error}</p>{/if}
</form>
