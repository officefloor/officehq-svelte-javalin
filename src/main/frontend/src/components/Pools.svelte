<script lang="ts" module>
  // A pool: a name and its members, each a person with a share percent.
  export type PoolMember = { personId: number; name: string; share: string };
  export type Pool = { id: number; name: string; members: PoolMember[] };
</script>

<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';
  import { cents, dueCents, formatCents } from '../money';

  // The sheet's pools. `loaded` changes on every sheet load, so the list is re-read then. `people`
  // is every person on the sheet (retired included): the ones a member may be chosen from, and
  // whether a member is retired (a retired member's share counts as 0.00 toward the total). `pot` is
  // the sheet's pot ('' for none), shared out as cuts among the members of each balanced pool.
  let {
    sheetId,
    loaded,
    people,
    pot = '',
  }: { sheetId: string; loaded: number; people: { id: number; name: string; retiredFrom: string | null }[]; pot?: string } = $props();

  type MemberForm = { personId: string; share: string; error: string; saving: boolean };

  let pools = $state<Pool[]>([]);
  let forms = $state<Record<number, MemberForm>>({});
  let nameInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/pools`);
  const retired = $derived(new Set(people.filter((p) => p.retiredFrom !== null).map((p) => p.id)));

  // A share in hundredths of a percent: whole cents of the percent string.
  const SHARE = /^\d{1,3}(\.\d{1,2})?$/;

  function totalOf(pool: Pool): number {
    return pool.members.reduce((sum, m) => sum + (retired.has(m.personId) ? 0 : cents(m.share)), 0);
  }

  // Each member's cut of the pot in whole cents, by person id; none (an empty map) when the pool is
  // not balanced or there is no pot. A member's cut is the pot times their share divided by 100,
  // rounded half to even; a retired member cuts 0.00. The remainder (the pot minus the cuts added up)
  // goes to the member with the largest share, the earliest added on a tie, so the cuts total the pot.
  function cutsOf(pool: Pool, total: number): Map<number, number> {
    const cuts = new Map<number, number>();
    if (pot === '' || total !== 10000) return cuts;
    const potCents = cents(pot);
    let sum = 0;
    let largest: PoolMember | null = null;
    for (const m of pool.members) {
      const share = retired.has(m.personId) ? 0 : cents(m.share);
      const cut = share === 0 ? 0 : dueCents(potCents, m.share);
      cuts.set(m.personId, cut);
      sum += cut;
      if (largest === null || share > (retired.has(largest.personId) ? 0 : cents(largest.share))) largest = m;
    }
    if (largest !== null) cuts.set(largest.personId, (cuts.get(largest.personId) ?? 0) + potCents - sum);
    return cuts;
  }

  // Each pool's member form, made when the pool is first shown.
  function withForms(list: Pool[]): Pool[] {
    for (const p of list) forms[p.id] ??= { personId: '', share: '', error: '', saving: false };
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
    const personId = Number(form.personId);
    if (!form.personId || !Number.isInteger(personId)) {
      form.error = 'Choose a person.';
      return;
    }
    const share = form.share.trim();
    if (!SHARE.test(share) || cents(share) <= 0 || cents(share) > 10000) {
      form.error = 'Type a share more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    if (pool.members.some((m) => m.personId === personId)) {
      form.error = 'That person is already in the pool.';
      return;
    }
    const path = base;
    form.saving = true;
    try {
      const added = await postJson<PoolMember>(`${path}/${pool.id}/members`, { personId, share });
      if (path === base) {
        pools = pools.map((p) => (p.id === pool.id ? { ...p, members: [...p.members, added] } : p));
        form.personId = '';
        form.share = '';
      }
    } catch (e) {
      if (path === base) {
        form.error =
          e instanceof HttpError && e.status === 409
            ? 'That person is already in the pool.'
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
      {@const cuts = cutsOf(pool, total)}
      <li data-testid="pool-row-{pool.name}">
        <strong data-testid="pool-name">{pool.name}</strong>
        Total share: <span data-testid="pool-total-share">{formatCents(total)}</span>
        Balanced: <span data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (m.personId)}
            <li data-testid="pool-member-{pool.name}-{m.personId}">
              <span data-testid="pool-member-name">{m.name}</span>
              <span data-testid="pool-share">{m.share}</span>
              <span data-testid="pool-cut">{cuts.has(m.personId) ? formatCents(cuts.get(m.personId) ?? 0) : ''}</span>
              {#if retired.has(m.personId)}<span data-testid="pool-member-retired">(retired)</span>{/if}
            </li>
          {/each}
        </ul>
        <form
          onsubmit={(e) => {
            e.preventDefault();
            void addMember(pool);
          }}
        >
          <select data-testid="pool-member-select" bind:value={form.personId} onchange={() => (form.error = '')}>
            <option value="">Choose a person</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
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
