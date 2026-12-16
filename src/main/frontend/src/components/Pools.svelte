<script lang="ts">
  import { session } from '../session.svelte';
  import { allPools, memberKey, people, poolCuts, type Pool } from '../people.svelte';
  import { postJson } from '../api/http';
  import PoolRow from './PoolRow.svelte';

  let name = $state('');
  let formError = $state('');
  let saving = $state(false);

  /** A cut in cents as the pool rows show it (two decimals). */
  function money(c: bigint): string {
    const neg = c < 0n;
    const a = neg ? -c : c;
    return `${neg ? '-' : ''}${a / 100n}.${(a % 100n).toString().padStart(2, '0')}`;
  }

  /** A CSV value, quoted when it holds a comma, a quote or a line break (quotes inside doubled). */
  function csvValue(v: string): string {
    return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
  }

  /**
   * Downloads every pool member as CSV: pools in the order added, members in the order added, a
   * pool member as pool:<name>, the cut as its row shows it (empty when none).
   */
  function exportPools(): void {
    const lines = ['pool,member,share,cut'];
    for (const pool of allPools()) {
      const cuts = poolCuts(pool);
      for (const m of pool.members) {
        const cut = cuts?.get(memberKey(m));
        lines.push([pool.name, m.pool != null ? `pool:${m.pool}` : m.name, m.share, cut == null ? '' : money(cut)]
          .map(csvValue).join(','));
      }
    }
    const url = URL.createObjectURL(new Blob([lines.join('\n') + '\n'], { type: 'text/csv' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = `pools-${session.sheet}.csv`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const n = name.trim();
    if (n === '') {
      formError = 'Type a name for the pool.';
      return;
    }
    if (people.pools.some((p) => p.name === n)) {
      formError = 'The sheet already has a pool of that name.';
      return;
    }
    if (people.crews.some((c) => c.name === n)) {
      formError = 'The sheet has a crew of that name, and a crew is a pool.';
      return;
    }
    saving = true;
    try {
      people.pools = await postJson<Pool[]>(`/api/sheets/${encodeURIComponent(session.sheet)}/pools`, { name: n });
      name = '';
    } catch {
      formError = 'The pool could not be added: its name may already be taken.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="pools">
  <h2>Pools</h2>
  <table data-testid="pools-list">
    <thead>
      <tr><th>Pool</th><th>Members</th><th>Total share</th><th>Balanced</th><th>Add member</th></tr>
    </thead>
    <tbody>
      {#each allPools() as pool (pool.name)}
        <PoolRow {pool} />
      {/each}
    </tbody>
  </table>
  <form data-testid="pool-form" onsubmit={submit}>
    <label>
      Pool name
      <input data-testid="pool-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if formError}<p data-testid="pool-form-error">{formError}</p>{/if}
  </form>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools (CSV)</button>
</section>
