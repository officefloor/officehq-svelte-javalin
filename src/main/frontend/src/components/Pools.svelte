<script lang="ts">
  import { session } from '../session.svelte';
  import { people, type Pool } from '../people.svelte';
  import { postJson } from '../api/http';
  import PoolRow from './PoolRow.svelte';

  let name = $state('');
  let formError = $state('');
  let saving = $state(false);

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
      {#each people.pools as pool (pool.name)}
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
</section>
