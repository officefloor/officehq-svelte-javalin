<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { getJson, postJson, HttpError, settled } from '../api/http';
  import { cents, formatCents } from '../money';
  import { viewToday } from '../session.svelte';
  import { csvValue, downloadCsv } from '../csv';
  import { crewPools, heldPeople, keyOf, poolCuts, totalOf as totalWith, type Pool, type PoolMember } from '../pools';

  // The sheet's pools, bindable so the people list can add up each person's cuts. `loaded` changes on
  // every sheet load, so the list is re-read then. `people` is every person on the sheet (retired included): the ones a member may be chosen from, and
  // whether a member is retired (left out of the cuts, though their share counts toward the total) or held
  // (a hold in force on the screen's day: no cut, though the share still counts toward the total). `pot` is
  // the sheet's pot ('' for none), shared out as cuts among the members of each balanced pool that is
  // a member of none; a pool that is a member of another shares out its cut in the pool above. `crews` is
  // the sheet's crews: each is shown as a pool too, after the pools, its lead and members at equal shares.
  // `periods` is the sheet's periods: closing or reopening one fixes its cuts or makes them live again.
  let {
    sheetId,
    loaded,
    people,
    pot = '',
    crews = [],
    periods = [],
    pools = $bindable([]),
  }: {
    sheetId: string;
    loaded: number;
    people: { id: number; name: string; retiredFrom: string | null; holds: { from: string; to: string | null }[] }[];
    pot?: string;
    crews?: { id: number; name: string; leadId: number | null; lead: string | null; members: { personId: number; name: string }[] }[];
    periods?: { id: number; closed: boolean; soft: boolean }[];
    pools?: Pool[];
  } = $props();

  // `member` is the chosen option: a person's id, or `pool:<pool id>`.
  type MemberForm = { member: string; share: string; from: string; to: string; error: string; saving: boolean };

  let forms = $state<Record<number, MemberForm>>({});
  let nameInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/pools`);
  const retired = $derived(new Set(people.filter((p) => p.retiredFrom !== null).map((p) => p.id)));

  // A share in hundredths of a percent: whole cents of the percent string.
  const SHARE = /^\d{1,3}(\.\d{1,2})?$/;
  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  function totalOf(pool: Pool): number {
    return totalWith(pool, retired, viewToday());
  }

  // A person with a hold in force on the screen's day cuts nothing; the others share out their cut.
  const held = $derived(heldPeople(people, viewToday()));
  // The pools as shown: the sheet's own, then each crew as a pool.
  const shown = $derived([...pools, ...crewPools(crews)]);
  const allCuts = $derived(poolCuts(shown, retired, pot, held, viewToday()));

  // The pools as they stood for each period (from the server): for a closed or soft-closed period, as
  // they stood at the moment it was closed (its cuts fixed then); for any other whose to-date is on or
  // before the screen's day, at the end of the period (the server rewinds the sheet to the to-date).
  // The pools and crews then, the pot, the retired people and the people held on `day`, the day the
  // cuts are worked out on (the to-date, or the sheet's today when the period was closed).
  type Stood = {
    period: string;
    to: string;
    day: string;
    pools: Pool[];
    crews: { id: number; name: string; leadId: number | null; lead: string | null; members: { personId: number; name: string }[] }[];
    pot: string;
    retired: number[];
    held: number[];
  };
  let history = $state<Stood[]>([]);

  // Each period's cuts, worked out as the screen works out the cuts now, on the period's day.
  const pastCuts = $derived(
    history.map((h) => ({
      period: h.period,
      cuts: poolCuts([...h.pools, ...crewPools(h.crews)], new Set(h.retired), h.pot, new Set(h.held), h.day),
    })),
  );

  // Re-read whenever the sheet is loaded or what is shown here changes (a change made on a period's
  // to-date counts toward it), a period closing or reopening included.
  const historyKey = $derived(
    JSON.stringify([loaded, viewToday(), pot, pools, crews, people.map((p) => [p.id, p.retiredFrom, p.holds]),
      periods.map((p) => [p.id, p.closed, p.soft])]),
  );
  $effect(() => {
    const path = `${base}/history`;
    void historyKey;
    let current = true;
    getJson<Stood[]>(path)
      .then((list) => {
        if (current) history = list;
      })
      .catch(() => {
        if (current) history = [];
      });
    return () => {
      current = false;
    };
  });

  // Each pool's member form, made when the pool is first shown.
  function withForms(list: Pool[]): Pool[] {
    for (const p of list) forms[p.id] ??= { member: '', share: '', from: '', to: '', error: '', saving: false };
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

  // Downloads every pool's members: pools in the order added, each pool's members in the order added,
  // a pool member as `pool:<name>`, with the share and the cut as shown (empty when none).
  async function exportPools(): Promise<void> {
    await settled(); // the cuts as the screen shows them once a reload (an as-of date set) is done
    const lines = ['pool,member,share,cut'];
    for (const pool of shown) {
      const cuts = allCuts.get(pool.id) ?? new Map<string, number>();
      for (const m of pool.members) {
        const key = keyOf(m);
        const fields = [pool.name, m.poolId !== null ? `pool:${m.name}` : m.name, m.share,
          cuts.has(key) ? formatCents(cuts.get(key) ?? 0) : ''];
        lines.push(fields.map(csvValue).join(','));
      }
    }
    downloadCsv(lines, `pools-${sheetId}.csv`);
  }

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
    if (crews.some((k) => k.name === name)) {
      error = 'There is already a crew of that name.';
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
            ? 'There is already a pool or a crew of that name.'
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
    const from = form.from.trim();
    const to = form.to.trim();
    if ((from && !DATE.test(from)) || (to && !DATE.test(to))) {
      form.error = 'Type the dates as yyyy-mm-dd, or leave them empty.';
      return;
    }
    if (from && to && to < from) {
      form.error = 'The to-date is before the from-date.';
      return;
    }
    if (!isPool && pool.members.some((m) => m.personId === chosenId)) {
      form.error = 'That person is already in the pool.';
      return;
    }
    const path = base;
    form.saving = true;
    try {
      const body = isPool ? { memberPoolId: chosenId, share, from, to } : { personId: chosenId, share, from, to };
      const added = await postJson<PoolMember>(`${path}/${pool.id}/members`, body);
      if (path === base) {
        pools = pools.map((p) => (p.id === pool.id ? { ...p, members: [...p.members, added] } : p));
        form.member = '';
        form.share = '';
        form.from = '';
        form.to = '';
      }
    } catch (e) {
      if (path === base) {
        form.error =
          e instanceof HttpError && e.status === 409
            ? isPool
              ? 'That pool cannot be added: a pool is a member of at most one pool, cannot contain itself, and a chain of pools is at most three deep.'
              : 'That person is already in the pool.'
            : e instanceof HttpError && e.status === 422
              ? 'The to-date is before the from-date.'
              : e instanceof HttpError && e.status === 400
                ? 'Type a share or a date as asked: a share more than 0.00 and at most 100.00 with up to two decimals, dates as yyyy-mm-dd.'
                : 'The member could not be added.';
      }
    } finally {
      form.saving = false;
    }
  }
</script>

<section data-testid="pools">
  <h3>Pools</h3>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export CSV</button>
  <form data-testid="pool-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="pool-form-name" bind:value={nameInput} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if error}<p data-testid="pool-form-error">{error}</p>{/if}
  </form>
  <ul data-testid="pool-list">
    {#each shown as pool (pool.id)}
      {@const form = forms[pool.id]}
      {@const total = totalOf(pool)}
      {@const cuts = allCuts.get(pool.id) ?? new Map<string, number>()}
      <li data-testid="pool-row-{pool.name}">
        <strong data-testid="pool-name">{pool.name}</strong>
        Total share: <span data-testid="pool-total-share">{showCents(total)}</span>
        Balanced: <span data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (keyOf(m))}
            {@const key = keyOf(m)}
            <li data-testid="pool-member-{pool.name}-{key}">
              <span data-testid="pool-member-name">{m.poolId !== null ? `pool:${m.name}` : m.name}</span>
              <span data-testid="pool-share">{fig(m.share)}</span>
              {#if m.from || m.to}<span data-testid="pool-member-dates">{m.from ?? '…'} – {m.to ?? 'open'}</span>{/if}
              <span data-testid="pool-cut">{cuts.has(key) ? showCents(cuts.get(key) ?? 0) : ''}</span>
              {#each pastCuts as past (past.period)}
                {@const then = past.cuts.get(pool.id)}
                <span data-testid="pool-cut-{past.period}" title="Cut at the end of {past.period}">{then?.has(key) ? showCents(then.get(key) ?? 0) : ''}</span>
              {/each}
              {#if m.personId !== null && retired.has(m.personId)}<span data-testid="pool-member-retired">(retired)</span>{/if}
            </li>
          {/each}
        </ul>
        {#if !pool.crew && form}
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
          <input
            data-testid="pool-member-from"
            placeholder="from yyyy-mm-dd (empty: open)"
            aria-label="Member from"
            bind:value={form.from}
            oninput={() => (form.error = '')}
          />
          <input
            data-testid="pool-member-to"
            placeholder="to yyyy-mm-dd (empty: open)"
            aria-label="Member to"
            bind:value={form.to}
            oninput={() => (form.error = '')}
          />
          <button type="submit" data-testid="pool-member-add" disabled={form.saving}>Add member</button>
          {#if form.error}<p data-testid="pool-error">{form.error}</p>{/if}
        </form>
        {/if}
      </li>
    {/each}
  </ul>
</section>
