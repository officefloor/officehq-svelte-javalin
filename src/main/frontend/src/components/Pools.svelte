<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import {
    pools,
    addPool,
    addPoolMember,
    poolTotalCents,
    allPoolCuts,
    memberKey,
    parentPool,
    fetchPoolHistory,
    periodPoolCuts,
    type Pool,
    type PoolMember,
    type PeriodPools,
  } from '../state/pools.svelte';
  import { periods } from '../state/periods.svelte';
  import { sheetToday } from '../state/session.svelte';
  import { people, poolMemberRetired, poolMemberHeld } from '../state/people.svelte';
  import { settings } from '../state/settings.svelte';
  import { downloadCsv } from '../csv';

  let name = $state('');
  let formError = $state('');
  let busy = false;

  const cutsByPool = $derived(allPoolCuts(pools.list, settings.values['pot'] ?? '', retired, poolMemberHeld));

  // Each period ended on or before the sheet's today, with its pools' cuts as they stood at its end,
  // and each closed or soft-closed period, with its pools' cuts fixed as they stood when it closed.
  let history = $state<PeriodPools[]>([]);
  const pastCuts = $derived(history.map((past) => ({ period: past.period, cuts: periodPoolCuts(past) })));

  // What the history is computed from: re-read from the store whenever any of it changes here.
  const historyKey = $derived(
    JSON.stringify([
      pools.sheet,
      sheetToday(),
      pools.list,
      periods.list,
      settings.values['pot'] ?? '',
      people.list.map((p) => [p.id, p.retiredFrom, p.holds]),
    ]),
  );
  let historyLoads = 0;
  $effect(() => {
    historyKey;
    const sheet = pools.sheet;
    const load = ++historyLoads;
    if (!sheet) {
      history = [];
      return;
    }
    fetchPoolHistory(sheet)
      .then((list) => {
        if (load === historyLoads && pools.sheet === sheet) history = list;
      })
      .catch(() => {
        if (load === historyLoads) history = [];
      });
  });

  // Per pool: the chosen member (a person id, or pool:<name>), the typed share and the pool's error.
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
  let froms = $state<Record<string, string>>({});
  let tos = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});
  const memberBusy = new Set<string>();

  const retired = poolMemberRetired;

  function memberName(m: PoolMember): string {
    if (m.pool !== null) return `pool:${m.pool}`;
    return people.list.find((x) => x.id === m.personId)?.name ?? m.name;
  }

  /** Downloads every pool's members as a CSV file: pools in the order added, each pool's members
   *  in the order added, with the names and cuts as the pool rows show them. */
  function exportPools(): void {
    const lines = [['pool', 'member', 'share', 'cut']];
    for (const pool of pools.list) {
      const cuts = cutsByPool.get(pool.name) ?? null;
      for (const m of pool.members) {
        lines.push([pool.name, memberName(m), m.share, cuts?.get(memberKey(m)) ?? '']);
      }
    }
    downloadCsv(lines, 'pools.csv');
  }

  function total(pool: Pool): number {
    return poolTotalCents(pool);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    formError = '';
    const n = name.trim();
    if (!n) {
      formError = 'Type the pool name.';
      return;
    }
    if (pools.list.some((p) => p.name === n)) {
      formError = pools.list.some((p) => p.name === n && p.crew)
        ? 'A crew of the sheet has that name.'
        : 'That pool is already on the sheet.';
      return;
    }
    busy = true;
    try {
      await addPool(n);
      name = '';
    } catch {
      formError = 'Could not add the pool: it is blank, already on the sheet, or a crew\'s name.';
    } finally {
      busy = false;
    }
  }

  async function addMember(pool: Pool): Promise<void> {
    if (memberBusy.has(pool.name)) return;
    errors[pool.name] = '';
    const member = chosen[pool.name] ?? '';
    const share = (shares[pool.name] ?? '').trim();
    if (!member) {
      errors[pool.name] = 'Choose a person or a pool.';
      return;
    }
    if (pool.members.some((m) => memberKey(m) === member)) {
      errors[pool.name] = 'That member is already in the pool.';
      return;
    }
    if (member === `pool:${pool.name}`) {
      errors[pool.name] = 'A pool cannot be a member of itself.';
      return;
    }
    if (member.startsWith('pool:') && parentPool(pools.list, member.slice(5))) {
      errors[pool.name] = 'That pool is already a member of a pool.';
      return;
    }
    const cents = /^\d{1,3}(\.\d{1,2})?$/.test(share) ? Math.round(Number(share) * 100) : NaN;
    if (!(cents > 0 && cents <= 10000)) {
      errors[pool.name] = 'A share is more than 0.00 and at most 100.00, with at most two decimals.';
      return;
    }
    const from = (froms[pool.name] ?? '').trim();
    const to = (tos[pool.name] ?? '').trim();
    const iso = /^\d{4}-\d{2}-\d{2}$/;
    if ((from && !iso.test(from)) || (to && !iso.test(to))) {
      errors[pool.name] = 'A from-date or to-date is yyyy-mm-dd, or blank.';
      return;
    }
    if (from && to && to < from) {
      errors[pool.name] = 'The to-date cannot be before the from-date.';
      return;
    }
    memberBusy.add(pool.name);
    try {
      await addPoolMember(pool.name, member, share, from, to);
      shares[pool.name] = '';
      froms[pool.name] = '';
      tos[pool.name] = '';
    } catch {
      errors[pool.name] =
        'Could not add the member: a bad share or dates, already in the pool, already in another pool, ' +
        'a pool containing itself, or a chain of pools more than three deep.';
    } finally {
      memberBusy.delete(pool.name);
    }
  }
</script>

<section data-testid="pools">
  <h2>Pools</h2>

  <form data-testid="pool-form" onsubmit={submit}>
    <label>
      Name
      <input type="text" data-testid="pool-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="pool-form-submit">Add pool</button>
    {#if formError}<p data-testid="pool-form-error" role="alert">{formError}</p>{/if}
  </form>

  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools CSV</button>

  <ul data-testid="pool-list">
    {#each pools.list as pool (pool.name)}
      {@const cuts = cutsByPool.get(pool.name) ?? null}
      <li data-testid="pool-row-{pool.name}">
        <strong>{pool.name}</strong>
        — total share <span data-testid="pool-total-share">{figure((total(pool) / 100).toFixed(2))}</span>,
        balanced <span data-testid="pool-balanced">{total(pool) === 10000 ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (memberKey(m))}
            <li data-testid="pool-member-{pool.name}-{m.pool !== null ? `pool-${m.pool}` : m.personId}">
              {memberName(m)}: <span data-testid="pool-share">{figure(m.share)}</span>{m.pool === null && retired(m) ? ' (retired)' : ''}{#if m.from || m.to}
                (<span data-testid="pool-member-dates">{m.from ?? '…'} – {m.to ?? '…'}</span>){/if}
              — cut <span data-testid="pool-cut">{figure(cuts?.get(memberKey(m)) ?? '')}</span>
              {#each pastCuts as past (past.period)}
                , {past.period}
                <span data-testid="pool-cut-{past.period}">{figure(past.cuts.get(pool.name)?.get(memberKey(m)) ?? '')}</span>
              {/each}
            </li>
          {/each}
        </ul>
        {#if pool.crew}
          <p>A crew: its lead and members at equal shares.</p>
        {:else}
        <label>
          Member
          <select
            data-testid="pool-member-select"
            bind:value={chosen[pool.name]}
            onchange={() => (errors[pool.name] = '')}
          >
            <option value="">—</option>
            {#each people.list as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
            {#each pools.list.filter((q) => !q.crew) as q (q.name)}
              <option value="pool:{q.name}">pool:{q.name}</option>
            {/each}
          </select>
        </label>
        <label>
          Share %
          <input
            type="text"
            data-testid="pool-member-share"
            bind:value={shares[pool.name]}
            oninput={() => (errors[pool.name] = '')}
          />
        </label>
        <label>
          From
          <input
            type="text"
            placeholder="yyyy-mm-dd"
            data-testid="pool-member-from"
            bind:value={froms[pool.name]}
            oninput={() => (errors[pool.name] = '')}
          />
        </label>
        <label>
          To
          <input
            type="text"
            placeholder="yyyy-mm-dd"
            data-testid="pool-member-to"
            bind:value={tos[pool.name]}
            oninput={() => (errors[pool.name] = '')}
          />
        </label>
        <button type="button" data-testid="pool-member-add" onclick={() => addMember(pool)}>Add member</button>
        {#if errors[pool.name]}<p data-testid="pool-error" role="alert">{errors[pool.name]}</p>{/if}
        {/if}
      </li>
    {/each}
  </ul>
</section>
