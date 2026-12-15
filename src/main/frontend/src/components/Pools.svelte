<script lang="ts">
  import { figure } from '../locale.svelte';
  import { pools, addPool, addPoolMember, type Pool, type PoolMember } from '../pools.svelte';
  import { people } from '../people.svelte';
  import { session, shownToday } from '../session.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { previewSettled } from '../preview.svelte';
  import { key as cutKey, inForce, poolCutsOf, retired, totalCents } from '../cuts.svelte';
  import { periods, type Period } from '../periods.svelte';
  import { settings } from '../settings.svelte';
  import { asOf } from '../asof.svelte';
  import { cutHistory, loadCutHistory } from '../cutHistory.svelte';

  /** Whether a period's cuts are fixed: it is closed or soft-closed, so it shows the cuts as they stood then. */
  function fixed(p: Period): boolean {
    return p.closed || p.soft;
  }

  /** The periods whose to-date is on or before the sheet's today, and every closed or soft-closed one: each
   *  member's line shows their cut at its end, or as fixed when it was closed. */
  const pastPeriods = $derived(periods.list.filter((p) => fixed(p) || (shownToday() !== null && p.to <= shownToday()!)));

  // The cuts at the end of the past periods are re-read whenever the sheet, its today, its periods or its pools change.
  $effect(() => {
    const sheet = session.sheet;
    const today = shownToday();
    const list = periods.list;
    void pools.list;
    void settings.pot;
    void asOf.date;
    if (sheet !== null && periods.sheet === sheet) void loadCutHistory(sheet, today, list).catch(() => {});
  });

  /** A member's cut for `period`: as fixed when it was closed or soft-closed, else at the end of the period;
   *  empty when there was none. */
  function pastCut(period: Period, pool: string, m: PoolMember): string {
    if (fixed(period)) return period.cuts?.[pool]?.[key(m)] ?? '';
    if (cutHistory.sheet !== session.sheet) return '';
    return cutHistory.byPeriod[period.name]?.[pool]?.[key(m)] ?? '';
  }

  let name = $state('');
  let formError = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  // The member form of each pool's row, and the error shown on it.
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
  let froms = $state<Record<string, string>>({});
  let tos = $state<Record<string, string>>({});
  let rowError = $state<{ pool: string; message: string } | null>(null);
  let adding = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const n = name.trim();
    if (n === '') {
      formError = 'Type a pool name.';
      return;
    }
    if (pools.list.some((p) => p.name === n)) {
      formError = pools.list.some((p) => p.name === n && p.crew)
        ? 'A crew of that name is already on the sheet.'
        : 'A pool of that name is already on the sheet.';
      return;
    }
    submitting = true;
    try {
      await addPool(n);
      name = '';
    } catch {
      formError = 'The pool could not be added.';
    } finally {
      submitting = false;
    }
  }

  async function addMember(event: SubmitEvent, pool: Pool): Promise<void> {
    event.preventDefault();
    if (adding) return;
    rowError = null;
    const choice = chosen[pool.name] ?? '';
    const memberPool = choice.startsWith('pool:') ? choice.slice('pool:'.length) : null;
    const personId = memberPool === null ? Number(choice) : 0;
    const share = (shares[pool.name] ?? '').trim();
    if (memberPool === null && !personId) {
      rowError = { pool: pool.name, message: 'Choose a person or a pool.' };
      return;
    }
    if (memberPool === null && pool.members.some((m) => m.personId === personId)) {
      rowError = { pool: pool.name, message: 'That person is already in the pool.' };
      return;
    }
    if (!/^\d+(\.\d{1,2})?$/.test(share) || Number(share) <= 0 || Number(share) > 100) {
      rowError = { pool: pool.name, message: 'A share is more than 0.00 and at most 100.00, with at most two decimals.' };
      return;
    }
    const from = (froms[pool.name] ?? '').trim();
    const to = (tos[pool.name] ?? '').trim();
    const iso = /^\d{4}-\d{2}-\d{2}$/;
    if ((from !== '' && !iso.test(from)) || (to !== '' && !iso.test(to))) {
      rowError = { pool: pool.name, message: 'A date is YYYY-MM-DD.' };
      return;
    }
    if (from !== '' && to !== '' && to < from) {
      rowError = { pool: pool.name, message: 'The to-date cannot be before the from-date.' };
      return;
    }
    adding = true;
    try {
      await addPoolMember(pool.name, memberPool !== null ? { pool: memberPool } : { personId }, share, from || null, to || null);
      shares[pool.name] = '';
      froms[pool.name] = '';
      tos[pool.name] = '';
    } catch {
      rowError = { pool: pool.name, message: 'The member could not be added.' };
    } finally {
      adding = false;
    }
  }

  /** A member's key among its pool's members: the person's id, or pool:<name> for a member pool. */
  const key = cutKey;

  /** The data-testid suffix of a member: the person's id, or pool-<name> for a member pool. */
  function testKey(m: PoolMember): string {
    return m.personId !== null ? String(m.personId) : `pool-${m.pool}`;
  }

  /** Download the pools as CSV: pools in the order added, each pool's members in the order added,
   *  a member pool as pool:<name>, and the cut as shown (empty when none). */
  async function exportPools(): Promise<void> {
    await previewSettled();
    const lines = ['pool,member,share,cut'];
    for (const pool of pools.list) {
      const poolCuts = poolCutsOf(pool.name);
      for (const m of pool.members) {
        const member = m.personId !== null ? m.name : `pool:${m.pool}`;
        lines.push([pool.name, member, m.share, poolCuts.get(key(m)) ?? ''].map(csvValue).join(','));
      }
    }
    downloadCsv(`pools-${session.sheet ?? 'sheet'}.csv`, lines);
  }

  function clearRow(pool: string): void {
    if (rowError?.pool === pool) rowError = null;
  }
</script>

<section data-testid="pools">
  <h2>Pools</h2>
  <form data-testid="pool-form" onsubmit={submit}>
    <label>Name <input data-testid="pool-form-name" bind:value={name} oninput={() => (formError = '')} /></label>
    <button type="submit" data-testid="pool-form-submit">Add pool</button>
    {#if formError}<p data-testid="pool-form-error" role="alert">{formError}</p>{/if}
  </form>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools CSV</button>
  <ul data-testid="pools-list">
    {#each pools.list as pool (pool.name)}
      {@const poolCuts = poolCutsOf(pool.name)}
      <li data-testid="pool-row-{pool.name}">
        <strong data-testid="pool-name">{pool.name}</strong>
        Total share <span data-testid="pool-total-share">{figure((totalCents(pool) / 100).toFixed(2))}</span>
        Balanced <span data-testid="pool-balanced">{totalCents(pool) === 10000 ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (key(m))}
            <li data-testid="pool-member-{pool.name}-{testKey(m)}">
              <span data-testid="pool-member-name">{m.name}</span>
              <span data-testid="pool-share">{figure(m.share)}</span>{#if retired(m)} (retired){/if}{#if m.from !== null || m.to !== null} ({m.from ?? '…'} to {m.to ?? '…'}){/if}{#if !inForce(m)} (not in force){/if}
              Cut <span data-testid="pool-cut">{figure(poolCuts.get(key(m)) ?? '')}</span>
              {#each pastPeriods as period (period.id)}
                {period.name} <span data-testid="pool-cut-{period.name}">{figure(pastCut(period, pool.name, m))}</span>
              {/each}
            </li>
          {/each}
        </ul>
        {#if pool.crew}
          <p>The crew's pool: its lead and members at equal shares.</p>
        {:else}
        <form onsubmit={(e) => addMember(e, pool)}>
          <label>
            Member
            <select data-testid="pool-member-select" bind:value={chosen[pool.name]} onchange={() => clearRow(pool.name)}>
              <option value="">—</option>
              {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
              {#each pools.list as other (other.name)}<option value="pool:{other.name}">pool:{other.name}</option>{/each}
            </select>
          </label>
          <label>Share <input data-testid="pool-member-share" bind:value={shares[pool.name]} oninput={() => clearRow(pool.name)} /></label>
          <label>From <input data-testid="pool-member-from" placeholder="YYYY-MM-DD" bind:value={froms[pool.name]} oninput={() => clearRow(pool.name)} /></label>
          <label>To <input data-testid="pool-member-to" placeholder="YYYY-MM-DD" bind:value={tos[pool.name]} oninput={() => clearRow(pool.name)} /></label>
          <button type="submit" data-testid="pool-member-add">Add member</button>
          {#if rowError?.pool === pool.name}<p data-testid="pool-error" role="alert">{rowError.message}</p>{/if}
        </form>
        {/if}
      </li>
    {/each}
  </ul>
</section>
