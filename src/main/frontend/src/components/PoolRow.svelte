<script lang="ts">
  import { HttpError } from '../api/http';
  import { people } from '../people.svelte';
  import { pools, addPoolMember, memberKey, SHARE, type Pool } from '../pools.svelte';

  let { pool }: { pool: Pool } = $props();

  let member = $state('');
  let share = $state('');
  let error = $state('');
  let submitting = false;

  async function add(): Promise<void> {
    if (submitting) return;
    error = '';
    const input = share.trim();
    if (!member) {
      error = 'Choose a member.';
      return;
    }
    const memberPool = member.startsWith('pool:') ? member.slice(5) : null;
    const personId = memberPool === null ? Number(member) : null;
    if (memberPool === null && pool.members.some((m) => m.personId === personId)) {
      error = 'That person is already in the pool.';
      return;
    }
    if (memberPool !== null && pool.members.some((m) => m.pool === memberPool)) {
      error = 'That pool is already in the pool.';
      return;
    }
    if (memberPool === pool.name) {
      error = 'A pool cannot be a member of itself.';
      return;
    }
    if (!SHARE.test(input) || Number(input) <= 0 || Number(input) > 100) {
      error = 'The share must be more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    submitting = true;
    try {
      await addPoolMember(pool.name, memberPool !== null ? { memberPool } : { personId: personId! }, input);
      member = '';
      share = '';
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | null)?.title : undefined;
      error = typeof title === 'string' && title ? `${title}.` : 'Could not add the member.';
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
    {#each pool.members as m (memberKey(m))}
      <li data-testid="pool-member-{pool.name}-{memberKey(m)}">
        <span data-testid="pool-member-name">{m.name}</span>
        <span data-testid="pool-share">{m.share}</span>
        <span data-testid="pool-cut">{m.cut ?? ''}</span>
        {#if m.retired}<span data-testid="pool-member-retired">retired</span>{/if}
      </li>
    {/each}
  </ul>
  <div oninput={() => (error = '')} onchange={() => (error = '')}>
    <select data-testid="pool-member-select" aria-label="Member" bind:value={member}>
      <option value="">Choose a member…</option>
      {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      {#each pools.list as p (p.name)}<option value="pool:{p.name}">pool:{p.name}</option>{/each}
    </select>
    <input data-testid="pool-member-share" aria-label="Share" inputmode="decimal" bind:value={share} />
    <button type="button" data-testid="pool-member-add" onclick={add}>Add member</button>
  </div>
  {#if error}<p data-testid="pool-error" role="alert">{error}</p>{/if}
</li>
