<script lang="ts">
  import { fig } from '../locale.svelte';
  import { pools, addPool, addPoolMember, memberKey, parseShare, poolCuts, poolTotal, periodCuts, loadPoolHistory, type Pool } from '../pools.svelte';
  import { periods } from '../periods.svelte';
  import { shownToday } from '../session.svelte';
  import { people } from '../people.svelte';
  import { crews } from '../crews.svelte';
  import { downloadCsv } from '../csv';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let error = $state('');
  let saving = $state(false);

  // Per pool: the member form's chosen member (a person id, or pool:<name>), typed share and error.
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
  let froms = $state<Record<string, string>>({});
  let tos = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});
  let adding = $state<Record<string, boolean>>({});

  // The periods whose to-date is on or before the sheet's today, each showing every member's cut as
  // it stood at the end of the period, and the closed or soft-closed ones, each showing the cuts fixed
  // when it was closed.
  const ended = $derived(
    periods.list.filter((p) => p.closed || p.softClosed || (shownToday() !== null && p.to <= shownToday())),
  );
  // The past to-dates (before the sheet's today) of the open ended periods, whose pools are read as
  // they stood then.
  const pastEnds = $derived(
    [...new Set(ended.filter((p) => !p.closed && !p.softClosed && p.to !== shownToday()).map((p) => p.to))]
      .sort().join(','),
  );

  $effect(() => {
    const dates = pastEnds === '' ? [] : pastEnds.split(',');
    loadPoolHistory(sheet, dates).catch(() => {});
  });

  /** Download every pool's members: pools in the order added, members in the order added, a pool
   *  member as pool:<name>, the cut as shown (empty when none). */
  function exportPools(): void {
    const lines = [['pool', 'member', 'share', 'cut'],
      ...pools.list.flatMap((pool) => {
        const cuts = poolCuts(pool);
        return pool.members.map((m) => [pool.name, m.memberPool !== null ? `pool:${m.name}` : m.name,
          m.share, cuts.get(memberKey(m)) ?? '']);
      })];
    downloadCsv(lines, `pools-${sheet}.csv`);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const n = name.trim();
    if (n === '') {
      error = 'Type the pool name.';
      return;
    }
    if (pools.list.some((p) => p.name === n)) {
      error = 'There is already a pool with that name.';
      return;
    }
    if (crews.list.some((w) => w.name === n)) {
      error = 'There is already a crew with that name.';
      return;
    }
    saving = true;
    try {
      await addPool(sheet, n);
      name = '';
    } catch {
      error = 'Could not add that pool: the name may already be used.';
    } finally {
      saving = false;
    }
  }

  async function addMember(event: SubmitEvent, pool: Pool): Promise<void> {
    event.preventDefault();
    if (adding[pool.name]) return;
    errors[pool.name] = '';
    const choice = chosen[pool.name] ?? '';
    const memberPool = choice.startsWith('pool:') ? choice.slice(5) : null;
    const personId = memberPool === null ? Number(choice) : 0;
    if (memberPool === null && !personId) {
      errors[pool.name] = 'Choose a person or a pool.';
      return;
    }
    const share = parseShare(shares[pool.name] ?? '');
    if (share === null) {
      errors[pool.name] = 'A share is more than 0.00 and at most 100.00, with at most two decimals.';
      return;
    }
    const from = (froms[pool.name] ?? '').trim();
    const to = (tos[pool.name] ?? '').trim();
    const iso = /^\d{4}-\d{2}-\d{2}$/;
    if ((from !== '' && !iso.test(from)) || (to !== '' && !iso.test(to))) {
      errors[pool.name] = 'A from- or to-date is yyyy-mm-dd, or blank for none.';
      return;
    }
    if (from !== '' && to !== '' && to < from) {
      errors[pool.name] = 'The to-date cannot be before the from-date.';
      return;
    }
    if (memberPool === null && pool.members.some((m) => m.personId === personId)) {
      errors[pool.name] = 'That person is already in the pool.';
      return;
    }
    if (memberPool === pool.name) {
      errors[pool.name] = 'A pool cannot be a member of itself.';
      return;
    }
    adding[pool.name] = true;
    try {
      await addPoolMember(sheet, pool.name, memberPool === null ? { personId } : { memberPool }, share, from, to);
      shares[pool.name] = '';
      froms[pool.name] = '';
      tos[pool.name] = '';
    } catch {
      errors[pool.name] = memberPool === null
        ? 'Could not add that member.'
        : 'Could not add that pool: a pool is in at most one pool, cannot contain itself, and a chain of pools is at most three deep.';
    } finally {
      adding[pool.name] = false;
    }
  }
</script>

<section data-testid="pools">
  <h3>Pools</h3>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools CSV</button>
  <ul data-testid="pools-list">
    {#each pools.list as pool (pool.name)}
      {@const t = poolTotal(pool)}
      {@const cuts = poolCuts(pool)}
      {@const history = periodCuts(pool, ended)}
      <li data-testid="pool-row-{pool.name}">
        <strong data-testid="pool-name">{pool.name}</strong>
        Total share <span data-testid="pool-total-share">{fig(t.total)}</span>
        Balanced <span data-testid="pool-balanced">{t.balanced ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (memberKey(m))}
            <li data-testid="pool-member-{pool.name}-{memberKey(m)}">
              <span>{m.memberPool !== null ? `pool:${m.name}` : m.name}</span>
              <span data-testid="pool-share">{fig(m.share)}</span>
              {#if m.from !== null || m.to !== null}
                <span>{m.from ?? '…'} – {m.to ?? '…'}</span>
              {/if}
              <span data-testid="pool-cut">{fig(cuts.get(memberKey(m)) ?? '')}</span>
              {#each ended as period (period.id)}
                <span title="Cut at the end of {period.name}">
                  {period.name}:
                  <span data-testid="pool-cut-{period.name}">{fig(history.get(period.name)?.get(memberKey(m)) ?? '')}</span>
                </span>
              {/each}
            </li>
          {/each}
        </ul>
        {#if pool.crew}
          <p>The crew's lead and members, at equal shares.</p>
        {:else}
          <form onsubmit={(e) => addMember(e, pool)}>
            <select
              data-testid="pool-member-select"
              bind:value={chosen[pool.name]}
              onchange={() => (errors[pool.name] = '')}
            >
              <option value="">Choose a person or a pool</option>
              {#each people.list as p (p.id)}
                <option value={String(p.id)}>{p.name}</option>
              {/each}
              {#each pools.list.filter((o) => !o.crew) as other (other.name)}
                <option value="pool:{other.name}">pool:{other.name}</option>
              {/each}
            </select>
            <label>
              Share %
              <input
                data-testid="pool-member-share"
                bind:value={shares[pool.name]}
                oninput={() => (errors[pool.name] = '')}
              />
            </label>
            <label>
              From
              <input
                data-testid="pool-member-from"
                placeholder="yyyy-mm-dd"
                bind:value={froms[pool.name]}
                oninput={() => (errors[pool.name] = '')}
              />
            </label>
            <label>
              To
              <input
                data-testid="pool-member-to"
                placeholder="yyyy-mm-dd"
                bind:value={tos[pool.name]}
                oninput={() => (errors[pool.name] = '')}
              />
            </label>
            <button type="submit" data-testid="pool-member-add" disabled={adding[pool.name]}>Add member</button>
            {#if errors[pool.name]}<p data-testid="pool-error" role="alert">{errors[pool.name]}</p>{/if}
          </form>
        {/if}
      </li>
    {/each}
  </ul>
  <form data-testid="pool-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="pool-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if error}<p data-testid="pool-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
