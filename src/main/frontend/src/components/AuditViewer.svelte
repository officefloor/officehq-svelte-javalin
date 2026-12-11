<script lang="ts">
  import { listAudit } from '../api/audit';

  // The audit viewer: the sheet's lines of the audit file, newest first, optionally only those
  // about one person. It reads the file each time it is shown; it keeps no record of its own.
  let { sheetId }: { sheetId: string } = $props();

  let filter = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let showing = $state(false);

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (showing) return;
    error = '';
    lines = [];
    showing = true;
    try {
      lines = await listAudit(sheetId, filter);
    } catch {
      error = 'Could not read the audit lines.';
    } finally {
      showing = false;
    }
  }
</script>

<section data-testid="audit-viewer">
  <h3>Audit</h3>
  <form onsubmit={show}>
    <label>
      Person
      <input data-testid="audit-filter" bind:value={filter} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="audit-show" disabled={showing}>Show</button>
    {#if error}
      <p role="alert" data-testid="audit-error">{error}</p>
    {/if}
  </form>
  <ol>
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
