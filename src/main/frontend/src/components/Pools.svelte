<script lang="ts">
  import { session } from '../session.svelte';
  import { pools, addPool, loadPools } from '../pools.svelte';
  import PoolRow from './PoolRow.svelte';

  let name = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // Every load of a sheet (including re-loading the same one) re-reads its pools.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    name = '';
    formError = '';
    loadPools(sheet).catch(() => (formError = 'Could not read the pools on this sheet.'));
  });

  let exportError = $state('');

  // A CSV value: wrapped in double quotes (with any quote inside doubled) when it holds a comma,
  // a quote or a line break.
  function csvValue(v: string): string {
    return /[",\r\n]/.test(v) ? `"${v.replaceAll('"', '""')}"` : v;
  }

  // Downloads every pool member, pools in the order added and members in the order added, with the
  // figures their rows show, re-read from the store first.
  async function exportPools(): Promise<void> {
    exportError = '';
    const sheet = session.sheet;
    try {
      await loadPools(sheet);
    } catch {
      exportError = 'Could not read the pools on this sheet.';
      return;
    }
    const lines = ['pool,member,share,cut'];
    for (const p of pools.list) {
      for (const m of p.members) {
        const member = m.pool !== null ? `pool:${m.pool}` : m.name;
        lines.push([p.name, member, m.share, m.cut ?? ''].map(csvValue).join(','));
      }
    }
    const blob = new Blob([lines.map((l) => l + '\n').join('')], { type: 'text/csv' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `pools-${sheet}.csv`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const input = name.trim();
    if (!input) {
      formError = 'Give the pool a name.';
      return;
    }
    if (pools.list.some((p) => p.name === input)) {
      formError = pools.list.some((p) => p.name === input && p.crew)
        ? 'A crew of that name is already on the sheet.'
        : 'A pool of that name is already on the sheet.';
      return;
    }
    submitting = true;
    try {
      await addPool(input);
      name = '';
    } catch {
      formError = 'Could not add the pool.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="pools">
  <h2>Pools</h2>
  <form data-testid="pool-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Name <input data-testid="pool-form-name" bind:value={name} /></label>
    <button type="submit" data-testid="pool-form-submit">Add pool</button>
    {#if formError}<p data-testid="pool-form-error" role="alert">{formError}</p>{/if}
  </form>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools</button>
  {#if exportError}<p data-testid="export-pools-error" role="alert">{exportError}</p>{/if}
  <ul data-testid="pools-list">
    {#each pools.list as pool (pool.name)}
      <PoolRow {pool} />
    {/each}
  </ul>
</section>
