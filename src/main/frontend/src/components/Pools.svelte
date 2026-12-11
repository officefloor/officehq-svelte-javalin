<script lang="ts">
  import { onMount } from 'svelte';
  import { addPool, listPools, type Pool } from '../api/pools';
  import type { Person } from '../api/people';
  import PoolRow from './PoolRow.svelte';

  // The sheet's pools: the form that adds one, and a row for each with its members.
  // The pools are bindable, so the people's cut totals can follow them.
  let {
    sheetId,
    people,
    pools = $bindable([]),
  }: { sheetId: string; people: Person[]; pools?: Pool[] } = $props();

  let listError = $state('');
  let name = $state('');
  let error = $state('');
  let saving = $state(false);

  onMount(async () => {
    try {
      pools = await listPools(sheetId);
    } catch {
      listError = 'Could not load the pools on this sheet.';
    }
  });

  /** Re-read every pool: a member added to one changes the pots, and so the cuts, of the pools below it. */
  async function reload(): Promise<void> {
    try {
      pools = await listPools(sheetId);
      listError = '';
    } catch {
      listError = 'Could not load the pools on this sheet.';
    }
  }

  function replace(pool: Pool): void {
    const i = pools.findIndex((p) => p.id === pool.id);
    if (i >= 0) pools[i] = pool;
    else pools.push(pool);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const n = name.trim();
    if (n === '') {
      error = 'Type a name for the pool.';
      return;
    }
    if (pools.some((p) => p.name.toLowerCase() === n.toLowerCase())) {
      error = `There is already a pool named ${n}.`;
      return;
    }
    saving = true;
    try {
      replace(await addPool(sheetId, n));
      name = '';
    } catch {
      error = `Could not add pool ${n}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="pools">
  <h3>Pools</h3>
  <form onsubmit={submit}>
    <label>
      Name
      <input data-testid="pool-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if error}
      <p role="alert" data-testid="pool-form-error">{error}</p>
    {/if}
  </form>
  {#if listError}
    <p role="alert">{listError}</p>
  {/if}
  <ul data-testid="pool-list">
    {#each pools as pool (pool.id)}
      <PoolRow {sheetId} {pool} {pools} {people} onchanged={reload} />
    {/each}
  </ul>
</section>
