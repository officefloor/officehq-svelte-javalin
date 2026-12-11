<script lang="ts">
  import { onMount } from 'svelte';
  import { HttpError } from '../api/http';
  import { addPool, listPools, parseShare, type Pool } from '../api/pools';
  import type { Person } from '../api/people';
  import PoolRow from './PoolRow.svelte';
  import { downloadCsv, toCsv } from '../csv';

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

  /** The cut a member's row shows: blank unless the pool's current shares total exactly 100.00 and the member is current. */
  function shownCut(pool: Pool, m: Pool['members'][number]): string {
    const total = pool.members.reduce((sum, x) => sum + (x.current ? (parseShare(x.share) ?? 0) : 0), 0);
    return total === 10000 && m.current ? (m.cut ?? '') : '';
  }

  /** Download the pools, re-read from the store, as CSV: one line per member, pools and members in the order added. */
  async function exportPools(): Promise<void> {
    try {
      pools = await listPools(sheetId);
      listError = '';
    } catch {
      listError = 'Could not load the pools on this sheet.';
      return;
    }
    const rows = pools.flatMap((pool) =>
      pool.members.map((m) => [
        pool.name,
        m.poolId !== null ? `pool:${m.name}` : m.name,
        m.share,
        shownCut(pool, m),
      ]),
    );
    downloadCsv(`pools-${sheetId}.csv`, toCsv([['pool', 'member', 'share', 'cut'], ...rows]));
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
    const taken = pools.find((p) => p.name.toLowerCase() === n.toLowerCase());
    if (taken) {
      error = `There is already a ${taken.crew ? 'crew' : 'pool'} named ${n}.`;
      return;
    }
    saving = true;
    try {
      replace(await addPool(sheetId, n));
      name = '';
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | undefined)?.title : undefined;
      error = e instanceof HttpError && e.status === 409 && typeof title === 'string'
        ? `${title}.`
        : `Could not add pool ${n}.`;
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
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools (CSV)</button>
  {#if listError}
    <p role="alert">{listError}</p>
  {/if}
  <ul data-testid="pool-list">
    {#each pools as pool (pool.id)}
      <PoolRow {sheetId} {pool} {pools} {people} onchanged={reload} />
    {/each}
  </ul>
</section>
