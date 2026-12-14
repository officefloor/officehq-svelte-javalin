<script lang="ts">
  import { importPeople } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let added = $state('');
  let updated = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    added = '';
    updated = '';
    if (text.trim() === '') {
      error = 'Paste at least one line of name,grade,terms,contact.';
      return;
    }
    saving = true;
    try {
      const r = await importPeople(sheet, text);
      added = String(r.added);
      updated = String(r.updated);
    } catch {
      error = 'Could not import those people: every line must be a valid person with a name given once and a contact no one else uses.';
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="import-form" onsubmit={submit}>
  <h4>Import people</h4>
  <label>
    Lines of name,grade,terms,contact
    <textarea data-testid="import-people" rows="4" bind:value={text} oninput={() => (error = '')}></textarea>
  </label>
  <button type="submit" data-testid="import-submit" disabled={saving}>Import people</button>
  <span>Added <strong data-testid="import-added">{added}</strong></span>
  <span>Updated <strong data-testid="import-updated">{updated}</strong></span>
  {#if error}<p data-testid="import-error" role="alert">{error}</p>{/if}
</form>
