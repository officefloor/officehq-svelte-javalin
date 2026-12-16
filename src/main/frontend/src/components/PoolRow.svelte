<script lang="ts">
  import { session } from '../session.svelte';
  import { people, retired, type Pool } from '../people.svelte';
  import { postJson } from '../api/http';

  let { pool }: { pool: Pool } = $props();

  let personId = $state('');
  let share = $state('');
  let error = $state('');
  let saving = $state(false);

  /** A share: more than 0.00, at most 100.00, up to two decimals. */
  const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

  function cents(text: string): number {
    return Math.round(Number(text) * 100);
  }

  /** The total of the members' shares, a retired member's (one with a retirement date) as 0.00. */
  const totalCents = $derived(
    pool.members.reduce((sum, m) => {
      const p = people.list.find((x) => x.id === m.personId);
      return sum + (p && retired(p) ? 0 : cents(m.share));
    }, 0),
  );

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second press before the first has answered
    error = '';
    const s = share.trim();
    if (personId === '') {
      error = 'Choose a person to add.';
      return;
    }
    if (pool.members.some((m) => String(m.personId) === personId)) {
      error = 'That person is in the pool already.';
      return;
    }
    if (!SHARE.test(s) || cents(s) <= 0 || cents(s) > 10000) {
      error = 'Type a share more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    saving = true;
    try {
      people.pools = await postJson<Pool[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/pools/${encodeURIComponent(pool.name)}/members`,
        { personId: Number(personId), share: s },
      );
      personId = '';
      share = '';
    } catch {
      error = 'The member could not be added: they may be in the pool already.';
    } finally {
      saving = false;
    }
  }
</script>

<tr data-testid="pool-row-{pool.name}">
  <td data-testid="pool-name">{pool.name}</td>
  <td>
    <ul>
      {#each pool.members as m (m.personId)}
        <li data-testid="pool-member-{pool.name}-{m.personId}">
          <span data-testid="pool-member-name">{m.name}</span>
          <span data-testid="pool-share">{m.share}</span>
        </li>
      {/each}
    </ul>
  </td>
  <td data-testid="pool-total-share">{(totalCents / 100).toFixed(2)}</td>
  <td data-testid="pool-balanced">{totalCents === 10000 ? 'yes' : 'no'}</td>
  <td>
    <form onsubmit={add}>
      <select data-testid="pool-member-select" bind:value={personId} onchange={() => (error = '')}>
        <option value="">Choose a person</option>
        {#each people.list as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
      <input data-testid="pool-member-share" placeholder="share %" bind:value={share} oninput={() => (error = '')} />
      <button type="submit" data-testid="pool-member-add" disabled={saving}>Add member</button>
      {#if error}<p data-testid="pool-error">{error}</p>{/if}
    </form>
  </td>
</tr>
