<script lang="ts">
  import { addPoolMember, totalCents, cuts, formatCents, type Pool } from '../pools.svelte';
  import { people } from '../people.svelte';

  let { sheet, pool }: { sheet: string; pool: Pool } = $props();

  let personId = $state<number | null>(null);
  let share = $state('');
  let error = $state('');
  let saving = $state(false);

  const total = $derived(totalCents(pool));
  const cutOf = $derived(cuts(pool));

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addPoolMember(sheet, pool, personId, share);
      share = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<li data-testid="pool-row-{pool.name}">
  <strong data-testid="pool-name">{pool.name}</strong>
  Total share <span data-testid="pool-total-share">{formatCents(total)}</span>
  Balanced <span data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</span>
  <ul>
    {#each pool.members as m (m.personId)}
      <li data-testid="pool-member-{pool.name}-{m.personId}">
        <span data-testid="pool-member-name">{m.name}</span>
        <span data-testid="pool-share">{m.share}</span>
        <span data-testid="pool-cut">{cutOf?.get(m.personId) ?? ''}</span>
      </li>
    {/each}
  </ul>
  <form onsubmit={submit}>
    <label>
      Person
      <select data-testid="pool-member-select" bind:value={personId} onchange={() => (error = '')}>
        <option value={null}>Choose…</option>
        {#each people.list as p (p.id)}
          <option value={p.id}>{p.name}</option>
        {/each}
      </select>
    </label>
    <label>Share <input data-testid="pool-member-share" bind:value={share} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="pool-member-add" disabled={saving}>Add member</button>
    {#if error}<p role="alert" data-testid="pool-error">{error}</p>{/if}
  </form>
</li>
