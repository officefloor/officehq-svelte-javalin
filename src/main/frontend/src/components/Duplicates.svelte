<script lang="ts">
  import { listDuplicates, type DuplicateClaims } from '../api/sheets';

  // The sheet's duplicate claims, one line per person, date and amount with two or more claims
  // (VOID and DELETED left out), as <name> <date> <amount> x<count>.
  let { sheetId }: { sheetId: string } = $props();

  let dups = $state<DuplicateClaims[]>([]);
  let loading = $state(false);
  let error = $state('');

  async function show(): Promise<void> {
    if (loading) return;
    error = '';
    dups = [];
    loading = true;
    try {
      dups = await listDuplicates(sheetId);
    } catch {
      error = 'Could not read the duplicate claims.';
    } finally {
      loading = false;
    }
  }
</script>

<section data-testid="dups-section">
  <h3>Duplicate claims</h3>
  <button type="button" data-testid="dups-show" disabled={loading} onclick={show}>Show duplicates</button>
  {#if error}
    <p role="alert" data-testid="dups-error">{error}</p>
  {/if}
  <ul data-testid="dups-list">
    {#each dups as d (`${d.personId}/${d.date}/${d.amount}`)}
      <li data-testid="dup-line">{d.name} {d.date} {d.amount} x{d.count}</li>
    {/each}
  </ul>
</section>
