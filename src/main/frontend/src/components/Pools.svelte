<script lang="ts">
  import { getJson, postJson } from '../api/http';
  import { cents, formatCents, figure } from '../money';
  import { csvValue, downloadCsv } from '../csv';
  import { session } from '../session.svelte';
  import { until } from '../ready.svelte';

  /** A member: a person (personId) or another pool (pool, its name), with its optional membership dates. */
  type Member = {
    personId: number | null;
    pool: string | null;
    name: string;
    share: string;
    retired: boolean;
    from: string | null;
    to: string | null;
  };
  /** A pool; crew is true for a crew's pool, whose members follow the crew (none are added here). */
  type Pool = { name: string; members: Member[]; totalShare: string; balanced: boolean; crew: boolean };

  let {
    sheet,
    people,
    pot,
    reload = 0,
    ready = true,
    oncuts,
  }: {
    sheet: string;
    /** The sheet's people (retired included): the ones a member is chosen from. */
    people: { id: number; name: string; retiredFrom: string | null; holds?: { from: string; to: string | null }[] }[];
    /** The sheet's pot ('' when none). */
    pot: string;
    /** Goes up when the pools must be read again (a merge moved their members). */
    reload?: number;
    /** The people and the sheet's settings (its pot) are loaded for the sheet as shown. */
    ready?: boolean;
    /** Told each person's cut total in cents, by person id: their cuts across every pool they are in. */
    oncuts?: (byPerson: Record<number, number>) => void;
  } = $props();

  let pools = $state<Pool[]>([]);
  let name = $state('');
  let error = $state('');
  let saving = $state(false);
  /** Per pool: the chosen member (a person's id, or pool:<name>), the typed share, and the pool's error. */
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
  let froms = $state<Record<string, string>>({});
  let tos = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/pools`);

  /** The pools are loaded for the sheet as shown (or failed to load). */
  let poolsLoaded = $state(false);

  $effect(() => {
    const at = url;
    void reload;
    poolsLoaded = false;
    getJson<Pool[]>(at)
      .then((loaded) => {
        if (at === url) pools = loaded;
      })
      .catch(() => (error = 'The pools could not be loaded.'))
      .finally(() => {
        if (at === url) poolsLoaded = true;
      });
  });

  /** The prefix that marks a pool chosen as a member in the member select. */
  const POOL = 'pool:';

  /** A member's key within its pool: the person's id, or pool-<name> for a pool. */
  function key(m: Member): string {
    return m.pool !== null ? `pool-${m.pool}` : String(m.personId);
  }

  /** Whether a member counts as retired: a retirement date is set, whatever the date (never a pool). */
  function retired(m: Member): boolean {
    if (m.pool !== null) return false;
    const p = people.find((x) => x.id === m.personId);
    return p ? p.retiredFrom !== null : m.retired;
  }

  /** Whether a member's dates include the sheet's today: one that does not is left out entirely. */
  function inForce(m: Member): boolean {
    const today = session.today ?? '';
    return (m.from === null || m.from <= today) && (m.to === null || today <= m.to);
  }

  /** The members whose dates include the sheet's today. */
  function current(pool: Pool): Member[] {
    return pool.members.filter(inForce);
  }

  /** Whether a member is a person with a hold in force on the sheet's today (never a pool). */
  function heldToday(m: Member): boolean {
    if (m.pool !== null) return false;
    const p = people.find((x) => x.id === m.personId);
    const today = session.today;
    return (p?.holds ?? []).some((h) => h.from <= today && (h.to === null || today <= h.to));
  }

  /** Whole cents times a share over the shares with a cut (all in cents), half to even. */
  function spreadCents(potCents: number, share: number, over: number): number {
    const product = BigInt(potCents) * BigInt(share);
    const den = BigInt(over);
    const whole = product / den;
    const rest = (product % den) * 2n;
    const up = rest > den || (rest === den && whole % 2n === 1n);
    return Number(up ? whole + 1n : whole);
  }

  /** A pool's total share in cents over its current members, a retired member's share as given. */
  function totalCents(pool: Pool): number {
    return current(pool).reduce((sum, m) => sum + cents(m.share), 0);
  }

  /** Each pool's cuts by member key (null: no cuts), each pool's pot being its cut in the pool above. */
  const allCuts = $derived.by(() => {
    const parent = new Map<string, Pool>();
    for (const p of pools) for (const m of p.members) if (m.pool !== null) parent.set(m.pool, p);
    const out = new Map<string, Map<string, number> | null>();
    const resolve = (pool: Pool, seen: Set<string>): Map<string, number> | null => {
      if (out.has(pool.name)) return out.get(pool.name) ?? null;
      if (seen.has(pool.name)) return null;
      seen.add(pool.name);
      const above = parent.get(pool.name);
      let potCents: number | null;
      if (above) {
        const aboveCuts = resolve(above, seen);
        potCents = aboveCuts?.get(`pool-${pool.name}`) ?? null;
      } else {
        potCents = pot.trim() === '' ? null : cents(pot);
      }
      const result = potCents === null ? null : cuts(pool, potCents);
      out.set(pool.name, result);
      return result;
    };
    for (const p of pools) resolve(p, new Set());
    return out;
  });

  /** Each person's cut total in cents: their cuts added up over every pool showing cuts. */
  const personCuts = $derived.by(() => {
    const out: Record<number, number> = {};
    for (const pool of pools) {
      const poolCuts = allCuts.get(pool.name);
      if (!poolCuts) continue;
      for (const m of pool.members) {
        if (m.personId === null) continue;
        out[m.personId] = (out[m.personId] ?? 0) + (poolCuts.get(key(m)) ?? 0);
      }
    }
    return out;
  });

  $effect(() => {
    oncuts?.(personCuts);
  });

  /**
   * Each member's cut in cents, by member key, or null when the pool is unbalanced or its every
   * current member is retired: the pot times the share over the shares of the members with a cut,
   * half to even (0 for a retired member or one held on the sheet's today, their share spread over
   * the others in proportion to theirs), with the remainder going to the member with the smallest
   * non-zero cut, the latest added on a tie (a member with no cut gets none; when no cut is
   * non-zero it goes to the last member with a share; every cut 0 when no member has one). A member
   * whose dates do not include the sheet's today has no cut at all.
   */
  function cuts(pool: Pool, potCents: number): Map<string, number> | null {
    if (totalCents(pool) !== 10000) return null;
    const members = current(pool);
    if (members.every(retired)) return null;
    const out = new Map<string, number>();
    const shareOf = (m: Member): number => (retired(m) || heldToday(m) ? 0 : cents(m.share));
    const over = members.reduce((sum, m) => sum + shareOf(m), 0);
    let sum = 0;
    let smallest: Member | null = null;
    let smallestCut = 0;
    let lastWithShare: Member | null = null;
    for (const m of members) {
      const share = shareOf(m);
      const cut = share === 0 ? 0 : spreadCents(potCents, share, over);
      out.set(key(m), cut);
      sum += cut;
      if (share > 0) lastWithShare = m;
      if (cut > 0 && (smallest === null || cut <= smallestCut)) {
        smallest = m;
        smallestCut = cut;
      }
    }
    const taker = smallest ?? lastWithShare;
    if (taker !== null) out.set(key(taker), (out.get(key(taker)) ?? 0) + potCents - sum);
    return out;
  }

  /**
   * Download the pools as a CSV file: pools in the order added, each pool's members in the order
   * added, a pool member as pool:<name>, and each cut as the screen shows it (empty when none).
   */
  async function exportPools(): Promise<void> {
    await until(() => poolsLoaded && ready);
    const lines = ['pool,member,share,cut'];
    for (const pool of pools) {
      const poolCuts = allCuts.get(pool.name) ?? null;
      for (const m of pool.members) {
        const cut = poolCuts?.has(key(m)) ? formatCents(poolCuts.get(key(m)) ?? 0) : '';
        const member = m.pool !== null ? `${POOL}${m.pool}` : m.name;
        lines.push([pool.name, member, m.share, cut].map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `pools-${sheet}.csv`);
  }

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const trimmed = name.trim();
    if (trimmed === '') {
      error = 'Type a pool name.';
      return;
    }
    if (pools.some((p) => p.name === trimmed)) {
      error = 'A pool with that name already exists.';
      return;
    }
    saving = true;
    try {
      pools = await postJson<Pool[]>(url, { name: trimmed });
    } catch {
      error = 'The pool could not be added: its name must not be blank or already used by a pool or a crew.';
    } finally {
      saving = false;
    }
  }

  function validShare(text: string): boolean {
    if (!/^\d{1,3}(\.\d{1,2})?$/.test(text)) return false;
    const c = cents(text);
    return c > 0 && c <= 10000;
  }

  async function addMember(pool: Pool): Promise<void> {
    errors[pool.name] = '';
    const choice = chosen[pool.name] ?? '';
    const memberPool = choice.startsWith(POOL) ? choice.slice(POOL.length) : null;
    const personId = memberPool === null ? Number(choice) : null;
    const share = (shares[pool.name] ?? '').trim();
    if (memberPool === null && !personId) {
      errors[pool.name] = 'Choose a person or a pool.';
      return;
    }
    if (personId !== null && pool.members.some((m) => m.personId === personId)) {
      errors[pool.name] = 'That person is already in the pool.';
      return;
    }
    if (!validShare(share)) {
      errors[pool.name] = 'A share is a percent more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    const from = (froms[pool.name] ?? '').trim();
    const to = (tos[pool.name] ?? '').trim();
    if (from !== '' && to !== '' && to < from) {
      errors[pool.name] = 'The to-date cannot be before the from-date.';
      return;
    }
    try {
      pools = await postJson<Pool[]>(`${url}/${encodeURIComponent(pool.name)}/members`, {
        personId,
        pool: memberPool,
        share,
        from,
        to,
      });
    } catch {
      errors[pool.name] =
        memberPool === null
          ? 'The member could not be added.'
          : 'That pool cannot be added: a pool is a member of at most one pool, never of itself through any chain, and a chain of pools is at most three deep.';
    }
  }
</script>

<section data-testid="pools">
  <h4>Pools</h4>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools</button>
  <form data-testid="pool-form" onsubmit={add} oninput={() => (error = '')}>
    <label>Name <input data-testid="pool-form-name" bind:value={name} /></label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if error}<p data-testid="pool-form-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="pool-list">
    {#each pools as pool (pool.name)}
      {@const total = totalCents(pool)}
      {@const poolCuts = allCuts.get(pool.name) ?? null}
      <li data-testid={`pool-row-${pool.name}`}>
        <strong data-testid="pool-name">{pool.name}</strong>
        <span>Total share <strong data-testid="pool-total-share">{figure(formatCents(total))}</strong></span>
        <span>Balanced <strong data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</strong></span>
        <ul>
          {#each pool.members as m (key(m))}
            <li data-testid={`pool-member-${pool.name}-${key(m)}`}>
              <span data-testid="pool-member-name">{m.name}</span>
              <strong data-testid="pool-share">{figure(m.share)}</strong>
              {#if m.from !== null || m.to !== null}<span>{m.from ?? '…'} – {m.to ?? '…'}</span>{/if}
              <span>Cut <strong data-testid="pool-cut">{figure(poolCuts?.has(key(m)) ? formatCents(poolCuts.get(key(m)) ?? 0) : '')}</strong></span>
              {#if retired(m)}<em>(retired)</em>{/if}
            </li>
          {/each}
        </ul>
        {#if !pool.crew}
        <form
          onsubmit={(e) => {
            e.preventDefault();
            addMember(pool);
          }}
          oninput={() => (errors[pool.name] = '')}
          onchange={() => (errors[pool.name] = '')}
        >
          <select data-testid="pool-member-select" bind:value={chosen[pool.name]}>
            <option value="">Choose a person or pool</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
            {#each pools as other (other.name)}
              <option value={`${POOL}${other.name}`}>{`${POOL}${other.name}`}</option>
            {/each}
          </select>
          <label>Share <input data-testid="pool-member-share" bind:value={shares[pool.name]} /></label>
          <label>From <input type="date" data-testid="pool-member-from" bind:value={froms[pool.name]} /></label>
          <label>To <input type="date" data-testid="pool-member-to" bind:value={tos[pool.name]} /></label>
          <button type="submit" data-testid="pool-member-add">Add member</button>
          {#if errors[pool.name]}<p data-testid="pool-error" role="alert">{errors[pool.name]}</p>{/if}
        </form>
        {/if}
      </li>
    {/each}
  </ul>
</section>
