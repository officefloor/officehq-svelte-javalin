<script lang="ts" module>
  // A pool: a name and its members, each a person (personId) or another pool (poolId) with a share
  // percent; the other id is null.
  export type PoolMember = { personId: number | null; poolId: number | null; name: string; share: string };
  export type Pool = { id: number; name: string; members: PoolMember[] };
</script>

<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';
  import { cents, dueCents, formatCents } from '../money';

  // The sheet's pools. `loaded` changes on every sheet load, so the list is re-read then. `people`
  // is every person on the sheet (retired included): the ones a member may be chosen from, and
  // whether a member is retired (a retired member's share counts as 0.00 toward the total). `pot` is
  // the sheet's pot ('' for none), shared out as cuts among the members of each balanced pool that is
  // a member of none; a pool that is a member of another shares out its cut in the pool above.
  let {
    sheetId,
    loaded,
    people,
    pot = '',
  }: { sheetId: string; loaded: number; people: { id: number; name: string; retiredFrom: string | null }[]; pot?: string } = $props();

  // `member` is the chosen option: a person's id, or `pool:<pool id>`.
  type MemberForm = { member: string; share: string; error: string; saving: boolean };

  let pools = $state<Pool[]>([]);
  let forms = $state<Record<number, MemberForm>>({});
  let nameInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/pools`);
  const retired = $derived(new Set(people.filter((p) => p.retiredFrom !== null).map((p) => p.id)));

  // A share in hundredths of a percent: whole cents of the percent string.
  const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

  // A member's key among its pool's members: the person's id, or `pool-<pool name>`.
  function keyOf(m: PoolMember): string {
    return m.poolId !== null ? `pool-${m.name}` : String(m.personId);
  }

  // A member's share in hundredths of a percent; a retired person's counts as 0.
  function shareOf(m: PoolMember): number {
    return m.personId !== null && retired.has(m.personId) ? 0 : cents(m.share);
  }

  function totalOf(pool: Pool): number {
    return pool.members.reduce((sum, m) => sum + shareOf(m), 0);
  }

  // Each member's cut of `potCents` in whole cents, by member key; none (an empty map) when the pool
  // is not balanced or there is no pot (null). A member's cut is the pot times their share divided by
  // 100, rounded half to even; a retired member cuts 0.00. The remainder (the pot minus the cuts added
  // up) goes to the member with the largest share, the earliest added on a tie, so the cuts total the pot.
  function cutsOf(pool: Pool, potCents: number | null): Map<string, number> {
    const cuts = new Map<string, number>();
    if (potCents === null || totalOf(pool) !== 10000) return cuts;
    let sum = 0;
    let largest: PoolMember | null = null;
    for (const m of pool.members) {
      const share = shareOf(m);
      const cut = share === 0 ? 0 : dueCents(potCents, m.share);
      cuts.set(keyOf(m), cut);
      sum += cut;
      if (largest === null || share > shareOf(largest)) largest = m;
    }
    if (largest !== null) cuts.set(keyOf(largest), (cuts.get(keyOf(largest)) ?? 0) + potCents - sum);
    return cuts;
  }

  // Every pool's cuts, by pool id. A pool that is a member of none shares out the sheet's pot; a pool
  // that is a member of another shares out its cut there (none when the pool above has no cuts).
  const allCuts = $derived.by(() => {
    const out = new Map<number, Map<string, number>>();
    const nested = new Set(pools.flatMap((p) => p.members.filter((m) => m.poolId !== null).map((m) => m.poolId)));
    const share = (pool: Pool, potCents: number | null, seen: Set<number>): void => {
      if (seen.has(pool.id)) return; // never loops, even on a bad store
      seen.add(pool.id);
      const cuts = cutsOf(pool, potCents);
      out.set(pool.id, cuts);
      for (const m of pool.members) {
        const child = m.poolId !== null ? pools.find((p) => p.id === m.poolId) : undefined;
        if (child) share(child, cuts.get(keyOf(m)) ?? null, seen);
      }
    };
    const seen = new Set<number>();
    for (const p of pools) if (!nested.has(p.id)) share(p, pot === '' ? null : cents(pot), seen);
    return out;
  });

  // Each pool's member form, made when the pool is first shown.
  function withForms(list: Pool[]): Pool[] {
    for (const p of list) forms[p.id] ??= { member: '', share: '', error: '', saving: false };
    return list;
  }

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    pools = [];
    forms = {};
    error = '';
    getJson<Pool[]>(path)
      .then((list) => {
        if (current) pools = withForms(list);
      })
      .catch(() => {
        if (current) error = 'The pools could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const name = nameInput.trim();
    if (!name) {
      error = 'Type the pool name.';
      return;
    }
    if (pools.some((p) => p.name === name)) {
      error = 'There is already a pool of that name.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const added = await postJson<Pool>(path, { name });
      if (path === base) {
        pools = withForms([...pools, added]);
        nameInput = '';
      }
    } catch (e) {
      if (path === base) {
        error =
          e instanceof HttpError && e.status === 409
            ? 'There is already a pool of that name.'
            : e instanceof HttpError && e.status === 400
              ? 'Type the pool name.'
              : 'The pool could not be added.';
      }
    } finally {
      saving = false;
    }
  }

  async function addMember(pool: Pool): Promise<void> {
    const form = forms[pool.id];
    if (form.saving) return;
    form.error = '';
    const isPool = form.member.startsWith('pool:');
    const chosenId = Number(isPool ? form.member.slice('pool:'.length) : form.member);
    if (!form.member || !Number.isInteger(chosenId)) {
      form.error = 'Choose a person or a pool.';
      return;
    }
    const share = form.share.trim();
    if (!SHARE.test(share) || cents(share) <= 0 || cents(share) > 10000) {
      form.error = 'Type a share more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    if (!isPool && pool.members.some((m) => m.personId === chosenId)) {
      form.error = 'That person is already in the pool.';
      return;
    }
    const path = base;
    form.saving = true;
    try {
      const body = isPool ? { memberPoolId: chosenId, share } : { personId: chosenId, share };
      const added = await postJson<PoolMember>(`${path}/${pool.id}/members`, body);
      if (path === base) {
        pools = pools.map((p) => (p.id === pool.id ? { ...p, members: [...p.members, added] } : p));
        form.member = '';
        form.share = '';
      }
    } catch (e) {
      if (path === base) {
        form.error =
          e instanceof HttpError && e.status === 409
            ? isPool
              ? 'That pool cannot be added: a pool is a member of at most one pool, cannot contain itself, and a chain of pools is at most three deep.'
              : 'That person is already in the pool.'
            : e instanceof HttpError && e.status === 400
              ? 'Type a share more than 0.00 and at most 100.00, with up to two decimals.'
              : 'The member could not be added.';
      }
    } finally {
      form.saving = false;
    }
  }
</script>

<section data-testid="pools">
  <h3>Pools</h3>
  <form data-testid="pool-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="pool-form-name" bind:value={nameInput} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if error}<p data-testid="pool-form-error">{error}</p>{/if}
  </form>
  <ul data-testid="pool-list">
    {#each pools as pool (pool.id)}
      {@const form = forms[pool.id]}
      {@const total = totalOf(pool)}
      {@const cuts = allCuts.get(pool.id) ?? new Map<string, number>()}
      <li data-testid="pool-row-{pool.name}">
        <strong data-testid="pool-name">{pool.name}</strong>
        Total share: <span data-testid="pool-total-share">{formatCents(total)}</span>
        Balanced: <span data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (keyOf(m))}
            {@const key = keyOf(m)}
            <li data-testid="pool-member-{pool.name}-{key}">
              <span data-testid="pool-member-name">{m.poolId !== null ? `pool:${m.name}` : m.name}</span>
              <span data-testid="pool-share">{m.share}</span>
              <span data-testid="pool-cut">{cuts.has(key) ? formatCents(cuts.get(key) ?? 0) : ''}</span>
              {#if m.personId !== null && retired.has(m.personId)}<span data-testid="pool-member-retired">(retired)</span>{/if}
            </li>
          {/each}
        </ul>
        <form
          onsubmit={(e) => {
            e.preventDefault();
            void addMember(pool);
          }}
        >
          <select data-testid="pool-member-select" bind:value={form.member} onchange={() => (form.error = '')}>
            <option value="">Choose a person or a pool</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
            {#each pools as other (other.id)}
              <option value="pool:{other.id}">pool:{other.name}</option>
            {/each}
          </select>
          <label>
            Share %
            <input data-testid="pool-member-share" inputmode="decimal" bind:value={form.share} oninput={() => (form.error = '')} />
          </label>
          <button type="submit" data-testid="pool-member-add" disabled={form.saving}>Add member</button>
          {#if form.error}<p data-testid="pool-error">{form.error}</p>{/if}
        </form>
      </li>
    {/each}
  </ul>
</section>
