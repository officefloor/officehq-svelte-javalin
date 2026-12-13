<script lang="ts">
  import { people } from '../people.svelte';
  import { addPoolMember, SHARE, type Pool } from '../pools.svelte';

  let { pool }: { pool: Pool } = $props();

  let member = $state('');
  let share = $state('');
  let error = $state('');
  let submitting = false;

  async function add(): Promise<void> {
    if (submitting) return;
    error = '';
    const personId = Number(member);
    const input = share.trim();
    if (!member) {
      error = 'Choose a person.';
      return;
    }
    if (pool.members.some((m) => m.personId === personId)) {
      error = 'That person is already in the pool.';
      return;
    }
    if (!SHARE.test(input) || Number(input) <= 0 || Number(input) > 100) {
      error = 'The share must be more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    submitting = true;
    try {
      await addPoolMember(pool.name, personId, input);
      member = '';
      share = '';
    } catch {
      error = 'Could not add the member.';
    } finally {
      submitting = false;
    }
  }
</script>

<li data-testid="pool-row-{pool.name}">
  <span data-testid="pool-name">{pool.name}</span>
  Total <span data-testid="pool-total-share">{pool.totalShare}</span>
  Balanced <span data-testid="pool-balanced">{pool.balanced ? 'yes' : 'no'}</span>
  <ul>
    {#each pool.members as m (m.personId)}
      <li data-testid="pool-member-{pool.name}-{m.personId}">
        <span data-testid="pool-member-name">{m.name}</span>
        <span data-testid="pool-share">{m.share}</span>
        <span data-testid="pool-cut">{m.cut ?? ''}</span>
        {#if m.retired}<span data-testid="pool-member-retired">retired</span>{/if}
      </li>
    {/each}
  </ul>
  <div oninput={() => (error = '')} onchange={() => (error = '')}>
    <select data-testid="pool-member-select" aria-label="Member" bind:value={member}>
      <option value="">Choose a person…</option>
      {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <input data-testid="pool-member-share" aria-label="Share" inputmode="decimal" bind:value={share} />
    <button type="button" data-testid="pool-member-add" onclick={add}>Add member</button>
  </div>
  {#if error}<p data-testid="pool-error" role="alert">{error}</p>{/if}
</li>
