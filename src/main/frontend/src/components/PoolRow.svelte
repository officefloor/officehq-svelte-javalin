<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { memberKey, periodCuts, people, poolCuts, poolTotalCents, type Pool } from '../people.svelte';
  import { postJson } from '../api/http';

  let { pool }: { pool: Pool } = $props();

  /** The chosen member: a person's id, or `pool:<name>` for a pool. */
  let member = $state('');
  let share = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  /** A share: more than 0.00, at most 100.00, up to two decimals. */
  const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

  function cents(text: string): number {
    return Math.round(Number(text) * 100);
  }

  /** The total of the members' shares, a retired member's (one with a retirement date) as 0.00. */
  const totalCents = $derived(poolTotalCents(pool));

  /** Each member's cut of the pool's pot by member key, or null (see poolCuts). */
  const cuts = $derived(poolCuts(pool));

  /** For every period ended by the sheet's today or closed, each member's cut for it: as fixed at
   *  its close while closed or soft-closed, else as it stood at its to-date (see periodCuts). */
  const history = $derived(
    people.periods
      .filter((p) => p.to <= session.today || p.closed || p.softClosed)
      .map((p) => ({ name: p.name, cuts: periodCuts(pool.name, p) })),
  );

  function money(c: bigint): string {
    const neg = c < 0n;
    const a = neg ? -c : c;
    return `${neg ? '-' : ''}${a / 100n}.${(a % 100n).toString().padStart(2, '0')}`;
  }

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second press before the first has answered
    error = '';
    const s = share.trim();
    if (member === '') {
      error = 'Choose a person or a pool to add.';
      return;
    }
    const poolName = member.startsWith('pool:') ? member.slice('pool:'.length) : null;
    if (poolName === null && pool.members.some((m) => m.pool == null && String(m.personId) === member)) {
      error = 'That person is in the pool already.';
      return;
    }
    if (!SHARE.test(s) || cents(s) <= 0 || cents(s) > 10000) {
      error = 'Type a share more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    const f = from.trim();
    const t = to.trim();
    if (f !== '' && t !== '' && t < f) {
      error = 'The to-date may not be before the from-date.';
      return;
    }
    saving = true;
    try {
      people.pools = await postJson<Pool[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/pools/${encodeURIComponent(pool.name)}/members`,
        poolName === null
          ? { personId: Number(member), share: s, from: f || null, to: t || null }
          : { pool: poolName, share: s, from: f || null, to: t || null },
      );
      member = '';
      share = '';
      from = '';
      to = '';
    } catch {
      error = poolName === null
        ? 'The member could not be added: they may be in the pool already.'
        : 'The pool could not be added: a pool is in at most one pool, never in itself, and at most three deep.';
    } finally {
      saving = false;
    }
  }
</script>

<tr data-testid="pool-row-{pool.name}">
  <td data-testid="pool-name">{pool.name}</td>
  <td>
    <ul>
      {#each pool.members as m (memberKey(m))}
        <li data-testid="pool-member-{pool.name}-{memberKey(m)}">
          <span data-testid="pool-member-name">{m.name}</span>
          <span data-testid="pool-share">{fig(m.share)}</span>
          {#if m.from || m.to}<span data-testid="pool-member-dates">{m.from ?? ''}–{m.to ?? ''}</span>{/if}
          <span data-testid="pool-cut">{fig(cuts?.has(memberKey(m)) ? money(cuts.get(memberKey(m))!) : '')}</span>
          {#each history as h (h.name)}
            <span class="cut-history">{h.name}: <span data-testid="pool-cut-{h.name}">{fig(h.cuts?.has(memberKey(m)) ? money(h.cuts.get(memberKey(m))!) : '')}</span></span>
          {/each}
        </li>
      {/each}
    </ul>
  </td>
  <td data-testid="pool-total-share">{fig((totalCents / 100).toFixed(2))}</td>
  <td data-testid="pool-balanced">{fig(totalCents === 10000 ? 'yes' : 'no')}</td>
  <td>
    {#if pool.crew}
      <span data-testid="pool-crew-note">Members are the crew's</span>
    {:else}
      <form onsubmit={add}>
        <select data-testid="pool-member-select" bind:value={member} onchange={() => (error = '')}>
          <option value="">Choose a person or pool</option>
          {#each people.list as p (p.id)}
            <option value={String(p.id)}>{p.name}</option>
          {/each}
          {#each people.pools as p (p.name)}
            <option value="pool:{p.name}">pool:{p.name}</option>
          {/each}
        </select>
        <input data-testid="pool-member-share" placeholder="share %" bind:value={share} oninput={() => (error = '')} />
        <input data-testid="pool-member-from" placeholder="from (yyyy-mm-dd)" bind:value={from} oninput={() => (error = '')} />
        <input data-testid="pool-member-to" placeholder="to (yyyy-mm-dd)" bind:value={to} oninput={() => (error = '')} />
        <button type="submit" data-testid="pool-member-add" disabled={saving}>Add member</button>
        {#if error}<p data-testid="pool-error">{error}</p>{/if}
      </form>
    {/if}
  </td>
</tr>
