<script lang="ts">
  import { HttpError } from '../api/http';
  import { addPoolMember, formatShare, parseShare, type Pool } from '../api/pools';
  import type { Person } from '../api/people';

  // One pool: its total share (a retired member's share counts as 0.00), whether it is balanced
  // (total exactly 100.00), its members with their shares and their cuts of the pot (as the store
  // worked them out; blank while the pool is unbalanced or there is no pot), and the entry that adds a member.
  let {
    sheetId,
    pool,
    people,
    onchanged,
  }: { sheetId: string; pool: Pool; people: Person[]; onchanged: (pool: Pool) => void } = $props();

  let personId = $state('');
  let share = $state('');
  let error = $state('');
  let saving = $state(false);

  /** Whether a member is retired: as the screen's people show it, else as the store sent it. */
  function retired(id: number, fallback: boolean): boolean {
    const p = people.find((x) => x.id === id);
    return p ? p.retiredFrom !== null : fallback;
  }

  const total = $derived(
    pool.members.reduce((sum, m) => sum + (retired(m.personId, m.retired) ? 0 : (parseShare(m.share) ?? 0)), 0),
  );

  async function add(): Promise<void> {
    if (saving) return;
    error = '';
    const id = Number(personId);
    if (personId === '' || !people.some((p) => p.id === id)) {
      error = 'Choose a person to add to the pool.';
      return;
    }
    if (pool.members.some((m) => m.personId === id)) {
      error = 'That person is already in this pool.';
      return;
    }
    if (parseShare(share) === null) {
      error = 'A share is a percent with two decimals, more than 0.00 and at most 100.00.';
      return;
    }
    saving = true;
    try {
      onchanged(await addPoolMember(sheetId, pool.id, id, share.trim()));
      share = '';
    } catch (e) {
      error = e instanceof HttpError && e.status === 409
        ? 'That person is already in this pool.'
        : 'Could not add the member to the pool.';
    } finally {
      saving = false;
    }
  }
</script>

<li data-testid="pool-row-{pool.name}">
  <strong data-testid="pool-name">{pool.name}</strong>
  Total <span data-testid="pool-total-share">{formatShare(total)}</span>
  Balanced <span data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</span>
  <ul>
    {#each pool.members as m (m.personId)}
      <li data-testid="pool-member-{pool.name}-{m.personId}">
        <span data-testid="pool-member-name">{m.name}</span>
        <span data-testid="pool-share">{m.share}</span>
        <span data-testid="pool-cut">{total === 10000 ? (m.cut ?? '') : ''}</span>
      </li>
    {/each}
  </ul>
  <label>
    Person
    <select data-testid="pool-member-select" bind:value={personId} onchange={() => (error = '')}>
      <option value="">Choose…</option>
      {#each people as p (p.id)}
        <option value={String(p.id)}>{p.name}</option>
      {/each}
    </select>
  </label>
  <label>
    Share
    <input data-testid="pool-member-share" bind:value={share} oninput={() => (error = '')} />
  </label>
  <button type="button" data-testid="pool-member-add" disabled={saving} onclick={add}>Add member</button>
  {#if error}
    <p role="alert" data-testid="pool-error">{error}</p>
  {/if}
</li>
