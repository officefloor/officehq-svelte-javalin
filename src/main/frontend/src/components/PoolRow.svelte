<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { addPoolMember, formatShare, parseShare, type MemberRef, type Pool } from '../api/pools';
  import type { Person } from '../api/people';

  // One pool: its total share (a retired member's share counts as given, and a member whose dates do
  // not include the sheet's today is left out), whether it is balanced
  // (total exactly 100.00), its members with their shares and their cuts of the pot (as the store
  // worked them out; blank while the pool is unbalanced or there is no pot), and the entry that adds a member:
  // a person, or another pool (chosen as pool:<name>; the store refuses a pool already in one, one
  // that would contain itself, or a chain of pools more than three deep). A crew's pool takes its
  // members from the crew, so it has no entry. Each member also shows its cut as it stood at the end
  // of every period that has ended (worked out by the store; blank when there was none then).
  let {
    sheetId,
    pool,
    pools,
    people,
    onchanged,
  }: { sheetId: string; pool: Pool; pools: Pool[]; people: Person[]; onchanged: () => void } = $props();

  /** The member chosen: '' for none, a person's id, or pool:<pool id>. */
  let choice = $state('');
  let share = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  const total = $derived(
    pool.members.reduce((sum, m) => sum + (!m.current ? 0 : (parseShare(m.share) ?? 0)), 0),
  );

  async function add(): Promise<void> {
    if (saving) return;
    error = '';
    let member: MemberRef;
    if (choice.startsWith('pool:')) {
      const id = Number(choice.slice(5));
      if (id === pool.id) {
        error = 'A pool cannot be a member of itself.';
        return;
      }
      member = { poolId: id };
    } else {
      const id = Number(choice);
      if (choice === '' || !people.some((p) => p.id === id)) {
        error = 'Choose a person or a pool to add to the pool.';
        return;
      }
      if (pool.members.some((m) => m.personId === id)) {
        error = 'That person is already in this pool.';
        return;
      }
      member = { personId: id };
    }
    if (parseShare(share) === null) {
      error = 'A share is a percent with two decimals, more than 0.00 and at most 100.00.';
      return;
    }
    if (from && to && to < from) {
      error = 'The to-date cannot be before the from-date.';
      return;
    }
    saving = true;
    try {
      await addPoolMember(sheetId, pool.id, member, share.trim(), from, to);
      share = '';
      from = '';
      to = '';
      onchanged();
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | undefined)?.title : undefined;
      error = e instanceof HttpError && e.status === 409
        ? (typeof title === 'string' ? `${title}.` : 'That member is already in this pool.')
        : 'Could not add the member to the pool.';
    } finally {
      saving = false;
    }
  }
</script>

<li data-testid="pool-row-{pool.name}">
  <strong data-testid="pool-name">{pool.name}</strong>
  Total <span data-testid="pool-total-share">{fig(formatShare(total))}</span>
  Balanced <span data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</span>
  <ul>
    {#each pool.members as m (m.personId ?? `pool-${m.poolId}`)}
      <li data-testid="pool-member-{pool.name}-{m.personId ?? `pool-${m.name}`}">
        <span data-testid="pool-member-name">{m.name}</span>
        <span data-testid="pool-share">{fig(m.share)}</span>
        <span data-testid="pool-cut">{fig(total === 10000 && m.current ? (m.cut ?? '') : '')}</span>
        {#each m.periodCuts ?? [] as pc (pc.period)}
          <span class="period-cut">{pc.period}: <span data-testid="pool-cut-{pc.period}">{fig(pc.cut)}</span></span>
        {/each}
      </li>
    {/each}
  </ul>
  {#if !pool.crew}
  <label>
    Member
    <select data-testid="pool-member-select" bind:value={choice} onchange={() => (error = '')}>
      <option value="">Choose…</option>
      {#each people as p (p.id)}
        <option value={String(p.id)}>{p.name}</option>
      {/each}
      {#each pools.filter((q) => !q.crew) as q (q.id)}
        <option value="pool:{q.id}">pool:{q.name}</option>
      {/each}
    </select>
  </label>
  <label>
    Share
    <input data-testid="pool-member-share" bind:value={share} oninput={() => (error = '')} />
  </label>
  <label>
    From
    <input type="date" data-testid="pool-member-from" bind:value={from} oninput={() => (error = '')} />
  </label>
  <label>
    To
    <input type="date" data-testid="pool-member-to" bind:value={to} oninput={() => (error = '')} />
  </label>
  <button type="button" data-testid="pool-member-add" disabled={saving} onclick={add}>Add member</button>
  {#if error}
    <p role="alert" data-testid="pool-error">{error}</p>
  {/if}
  {/if}
</li>
