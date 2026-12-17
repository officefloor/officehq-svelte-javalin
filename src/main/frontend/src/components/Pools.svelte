<script lang="ts">
  import { allPools, addPool, cuts, memberKey } from '../pools.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import PoolRow from './PoolRow.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let error = $state('');
  let saving = $state(false);

  // Download every pool's members: pools in the order added, members in the order added, a pool
  // member as pool:<name>, the cut as shown (empty when none).
  function exportPools(): void {
    const lines = ['pool,member,share,cut'];
    for (const pool of allPools()) {
      const cutOf = cuts(pool);
      for (const m of pool.members) {
        const member = m.poolId !== null ? `pool:${m.name}` : m.name;
        lines.push([pool.name, member, m.share, cutOf?.get(memberKey(m)) ?? ''].map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `pools-${sheet}.csv`);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addPool(sheet, name);
      name = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="pools">
  <h3>Pools</h3>
  <form data-testid="pool-form" onsubmit={submit}>
    <label>Name <input data-testid="pool-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if error}<p role="alert" data-testid="pool-form-error">{error}</p>{/if}
  </form>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools CSV</button>
  <ul data-testid="pool-list">
    {#each allPools() as pool (pool.id)}
      <PoolRow {sheet} {pool} />
    {/each}
  </ul>
</section>
