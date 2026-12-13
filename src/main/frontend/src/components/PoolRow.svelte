<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { people } from '../people.svelte';
  import { pools, addPoolMember, memberKey, SHARE, type Pool } from '../pools.svelte';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let { pool }: { pool: Pool } = $props();

  let member = $state('');
  let share = $state('');
  let from = $state('');
  let to = $state('');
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
    const fromInput = from.trim();
    const toInput = to.trim();
    if ((fromInput && !DATE.test(fromInput)) || (toInput && !DATE.test(toInput))) {
      error = 'A date must be yyyy-mm-dd.';
      return;
    }
    if (fromInput && toInput && toInput < fromInput) {
      error = 'The to-date cannot be before the from-date.';
      return;
    }
    submitting = true;
    try {
      await addPoolMember(pool.name, memberPool !== null ? { memberPool } : { personId: personId! }, input, fromInput, toInput);
      member = '';
      share = '';
      from = '';
      to = '';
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
  Total <span data-testid="pool-total-share">{fig(pool.totalShare)}</span>
  Balanced <span data-testid="pool-balanced">{pool.balanced ? 'yes' : 'no'}</span>
  {#if pool.crew}<span data-testid="pool-crew">crew</span>{/if}
  <ul>
    {#each pool.members as m (memberKey(m))}
      <li data-testid="pool-member-{pool.name}-{memberKey(m)}">
        <span data-testid="pool-member-name">{m.name}</span>
        <span data-testid="pool-share">{fig(m.share)}</span>
        <span data-testid="pool-cut">{fig(m.cut ?? '')}</span>
        {#each m.cutHistory ?? [] as h (h.period)}<span data-testid="pool-cut-{h.period}" title={h.period}>{fig(h.cut ?? '')}</span>{/each}
        {#if m.from || m.to}<span data-testid="pool-member-dates">{m.from ?? '…'} – {m.to ?? '…'}</span>{/if}
        {#if !m.active}<span data-testid="pool-member-inactive">not in force</span>{/if}
        {#if m.retired}<span data-testid="pool-member-retired">retired</span>{/if}
      </li>
    {/each}
  </ul>
  {#if !pool.crew}
    <div oninput={() => (error = '')} onchange={() => (error = '')}>
      <select data-testid="pool-member-select" aria-label="Member" bind:value={member}>
        <option value="">Choose a member…</option>
        {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
        {#each pools.list.filter((p) => !p.crew) as p (p.name)}<option value="pool:{p.name}">pool:{p.name}</option>{/each}
      </select>
      <input data-testid="pool-member-share" aria-label="Share" inputmode="decimal" bind:value={share} />
      <input data-testid="pool-member-from" aria-label="From" placeholder="from (yyyy-mm-dd)" bind:value={from} />
      <input data-testid="pool-member-to" aria-label="To" placeholder="to (yyyy-mm-dd)" bind:value={to} />
      <button type="button" data-testid="pool-member-add" onclick={add}>Add member</button>
    </div>
    {#if error}<p data-testid="pool-error" role="alert">{error}</p>{/if}
  {/if}
</li>
