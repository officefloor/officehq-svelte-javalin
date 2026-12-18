<script lang="ts">
  import { session } from '../state/session.svelte';
  import { getAuditLines } from '../api/audit';

  const sheet = session.sheet;

  let filter = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let loading = $state(false);

  async function show(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    lines = [];
    loading = true;
    try {
      lines = await getAuditLines(sheet, filter);
    } catch {
      error = 'Could not read the audit.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="audit-viewer">
  <h3>Audit</h3>
  <form onsubmit={show} oninput={() => (error = '')}>
    <label>
      Person
      <input data-testid="audit-filter" bind:value={filter} placeholder="all" />
    </label>
    <button type="submit" data-testid="audit-show" disabled={loading}>Show</button>
    {#if error}<p data-testid="audit-error" role="alert">{error}</p>{/if}
  </form>
  <ol data-testid="audit-lines">
    {#each lines as line, i (i)}
      <li data-testid="audit-line">{line}</li>
    {/each}
  </ol>
</section>
