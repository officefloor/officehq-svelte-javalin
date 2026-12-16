<script lang="ts">
  import { pools, addPool } from '../pools.svelte';
  import PoolRow from './PoolRow.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let error = $state('');
  let saving = $state(false);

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
  <ul data-testid="pool-list">
    {#each pools.list as pool (pool.id)}
      <PoolRow {sheet} {pool} />
    {/each}
  </ul>
</section>
