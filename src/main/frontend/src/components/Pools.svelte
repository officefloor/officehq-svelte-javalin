<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { session } from '../state/session.svelte';
  import { HttpError } from '../api/http';
  import { SHARE, addPool, addPoolMember, allCuts, cutHistory, getPools, memberKey, totalHundredths, type Pool, type PoolMember } from '../api/pools';
  import { holdCovers, type Person } from '../api/people';
  import type { Crew } from '../api/crews';
  import { downloadCsv } from '../lib/csv';

  let { people, crews = [], pools = $bindable([]) }: {
    people: Person[];
    /** The sheet's crews as last read: each is also a pool, so the pools are re-read when they change. */
    crews?: Crew[];
    pools?: Pool[];
  } = $props();

  const sheet = session.sheet;

  let name = $state('');
  let formError = $state('');
  let saving = $state(false);
  /** Per pool id: the member chosen (a person's id, or pool:<id>), the share typed. */
  let chosen = $state<Record<number, string>>({});
  let shares = $state<Record<number, string>>({});
  /** Per pool id: the membership's from-date and to-date typed (blank: open). */
  let froms = $state<Record<number, string>>({});
  let tos = $state<Record<number, string>>({});
  /** The error shown on one pool's row. */
  let rowError = $state<{ id: number; message: string } | null>(null);

  // Re-read whenever someone joins or leaves the list (a merge moves pool memberships), or the
  // crews change (each crew is also a pool).
  $effect(() => {
    void people.length;
    void crews;
    getPools(sheet).then((p) => (pools = p)).catch(() => (formError = 'Could not load the pools.'));
  });

  function message(e: unknown, fallback: string): string {
    if (e instanceof HttpError && e.body && typeof e.body === 'object' && 'title' in e.body) {
      return String((e.body as { title: unknown }).title);
    }
    return fallback;
  }

  /** A member gets no cut once retired: as the people list now shows them, else as last read. */
  function retired(m: PoolMember): boolean {
    if (m.personId === null) return false;
    const p = people.find((x) => x.id === m.personId);
    return p ? p.retiredFrom !== null : m.retired;
  }

  /** A member gets no cut while on hold on the sheet's today: as the people list now shows them, else as last read. */
  function held(m: PoolMember): boolean {
    if (m.personId === null) return false;
    const p = people.find((x) => x.id === m.personId);
    return p ? p.holds.some((h) => holdCovers(h, session.today)) : m.held;
  }

  function memberName(m: PoolMember): string {
    return people.find((x) => x.id === m.personId)?.name ?? m.name;
  }

  const poolCuts = $derived(allCuts(pools, { retired, held, today: session.today }));

  function total(p: Pool): number {
    return totalHundredths(p.members, { retired, held, today: session.today });
  }

  /** Download the pools as a CSV file: pools in the order added, each one's members in the order
   *  added, a pool member as pool:<name>, the cut as its row shows it (empty when none). */
  function exportPools(): void {
    const lines = [['pool', 'member', 'share', 'cut'],
      ...pools.flatMap((pool) => pool.members.map((m) => [
        pool.name,
        m.poolId !== null ? `pool:${m.name}` : memberName(m),
        m.share,
        poolCuts.get(pool.id)?.get(memberKey(m)) ?? '',
      ]))];
    downloadCsv(lines, `pools-${sheet}.csv`);
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    formError = '';
    const wanted = name.trim();
    if (!wanted) {
      formError = 'Type a name.';
      return;
    }
    if (pools.some((p) => p.name === wanted && p.crewId === null)) {
      formError = `${wanted} is already a pool.`;
      return;
    }
    if (crews.some((c) => c.name === wanted) || pools.some((p) => p.name === wanted)) {
      formError = `${wanted} is already a crew.`;
      return;
    }
    saving = true;
    try {
      pools = await addPool(sheet, wanted);
      name = '';
    } catch (e) {
      formError = message(e, `Could not add ${wanted}.`);
    } finally {
      saving = false;
    }
  }

  async function addMember(pool: Pool): Promise<void> {
    rowError = null;
    const pick = chosen[pool.id] ?? '';
    const memberPoolId = pick.startsWith('pool:') ? Number(pick.slice(5)) : 0;
    const personId = memberPoolId ? 0 : Number(pick);
    const share = (shares[pool.id] ?? '').trim();
    if (!personId && !memberPoolId) {
      rowError = { id: pool.id, message: 'Choose a person or a pool.' };
      return;
    }
    if (personId && pool.members.some((m) => m.personId === personId)) {
      rowError = { id: pool.id, message: 'That person is already in the pool.' };
      return;
    }
    const hundredths = SHARE.test(share) ? Math.round(Number(share) * 100) : 0;
    if (hundredths <= 0 || hundredths > 10000) {
      rowError = { id: pool.id, message: 'The share must be more than 0.00 and at most 100.00, with two decimals.' };
      return;
    }
    const from = (froms[pool.id] ?? '').trim();
    const to = (tos[pool.id] ?? '').trim();
    if (from && to && to < from) {
      rowError = { id: pool.id, message: 'The to-date must not be before the from-date.' };
      return;
    }
    try {
      pools = await addPoolMember(
        sheet,
        pool.id,
        memberPoolId ? { memberPoolId } : { personId },
        share,
        from || null,
        to || null,
      );
      shares[pool.id] = '';
      froms[pool.id] = '';
      tos[pool.id] = '';
    } catch (e) {
      rowError = { id: pool.id, message: message(e, 'Could not add the member.') };
    }
  }

  function clearRowError(id: number): void {
    if (rowError?.id === id) rowError = null;
  }
</script>

<section data-testid="pools">
  <h3>Pools</h3>
  <ul data-testid="pool-list">
    {#each pools as pool (pool.id)}
      {@const t = total(pool)}
      {@const cut = poolCuts.get(pool.id) ?? null}
      <li data-testid={`pool-row-${pool.name}`}>
        <strong data-testid="pool-name">{pool.name}</strong>
        <span>total share <span data-testid="pool-total-share">{fig((t / 100).toFixed(2))}</span></span>
        <span>balanced <span data-testid="pool-balanced">{t === 10000 ? 'yes' : 'no'}</span></span>
        <ul>
          {#each pool.members as m (memberKey(m))}
            <li data-testid={`pool-member-${pool.name}-${memberKey(m)}`}>
              <span data-testid="pool-member-name">{m.poolId !== null ? `pool:${m.name}` : memberName(m)}</span>
              <span data-testid="pool-share">{fig(m.share)}</span>
              <span>cut <span data-testid="pool-cut">{fig(cut?.get(memberKey(m)) ?? '')}</span></span>
              {#each cutHistory(pool, m) as [period, past] (period)}
                <span>{period} <span data-testid={`pool-cut-${period}`}>{fig(past)}</span></span>
              {/each}
              {#if m.from || m.to}<span>({m.from ?? '…'} – {m.to ?? '…'})</span>{/if}
              {#if retired(m)}<span>(retired)</span>{/if}
            </li>
          {/each}
        </ul>
        <label>
          Member
          <select data-testid="pool-member-select" bind:value={chosen[pool.id]} onchange={() => clearRowError(pool.id)}>
            <option value="">—</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
            {#each pools.filter((q) => q.crewId === null) as q (q.id)}
              <option value={`pool:${q.id}`}>pool:{q.name}</option>
            {/each}
          </select>
        </label>
        <label>
          Share %
          <input data-testid="pool-member-share" bind:value={shares[pool.id]} oninput={() => clearRowError(pool.id)} />
        </label>
        <label>
          From
          <input type="date" data-testid="pool-member-from" bind:value={froms[pool.id]} oninput={() => clearRowError(pool.id)} />
        </label>
        <label>
          To
          <input type="date" data-testid="pool-member-to" bind:value={tos[pool.id]} oninput={() => clearRowError(pool.id)} />
        </label>
        <button type="button" data-testid="pool-member-add" onclick={() => addMember(pool)}>Add member</button>
        {#if rowError?.id === pool.id}<p data-testid="pool-error" role="alert">{rowError.message}</p>{/if}
      </li>
    {/each}
  </ul>
  <button type="button" data-testid="export-pools" onclick={exportPools}>Export pools CSV</button>
  <form data-testid="pool-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>
      Pool name
      <input data-testid="pool-form-name" bind:value={name} />
    </label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if formError}<p data-testid="pool-form-error" role="alert">{formError}</p>{/if}
  </form>
</section>
