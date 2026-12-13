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
      formError = 'A pool of that name is already on the sheet.';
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
  <ul data-testid="pools-list">
    {#each pools.list as pool (pool.name)}
      <PoolRow {pool} />
    {/each}
  </ul>
</section>
