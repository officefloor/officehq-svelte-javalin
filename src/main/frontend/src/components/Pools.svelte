<script lang="ts">
  import { getJson, postJson } from '../api/http';
  import { cents, dueCents, formatCents } from '../money';

  type Member = { personId: number; name: string; share: string; retired: boolean };
  type Pool = { name: string; members: Member[]; totalShare: string; balanced: boolean };

  let {
    sheet,
    people,
    pot,
    reload = 0,
  }: {
    sheet: string;
    /** The sheet's people (retired included): the ones a member is chosen from. */
    people: { id: number; name: string; retiredFrom: string | null }[];
    /** The sheet's pot ('' when none). */
    pot: string;
    /** Goes up when the pools must be read again (a merge moved their members). */
    reload?: number;
  } = $props();

  let pools = $state<Pool[]>([]);
  let name = $state('');
  let error = $state('');
  let saving = $state(false);
  /** Per pool: the chosen person, the typed share, and the pool's error. */
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/pools`);

  $effect(() => {
    const at = url;
    void reload;
    getJson<Pool[]>(at)
      .then((loaded) => {
        if (at === url) pools = loaded;
      })
      .catch(() => (error = 'The pools could not be loaded.'));
  });

  /** Whether a member counts as retired: a retirement date is set, whatever the date. */
  function retired(m: Member): boolean {
    const p = people.find((x) => x.id === m.personId);
    return p ? p.retiredFrom !== null : m.retired;
  }

  function totalCents(pool: Pool): number {
    return pool.members.reduce((sum, m) => sum + (retired(m) ? 0 : cents(m.share)), 0);
  }

  /**
   * Each member's cut in cents, by person id, or null when the pool is unbalanced or there is no
   * pot: the pot times the share over 100, half to even (0 for a retired member), with the
   * remainder going to the member with the largest share, the earliest added on a tie.
   */
  function cuts(pool: Pool): Map<number, number> | null {
    if (pot.trim() === '' || totalCents(pool) !== 10000) return null;
    const potCents = cents(pot);
    const out = new Map<number, number>();
    let sum = 0;
    let largest: Member | null = null;
    for (const m of pool.members) {
      const share = retired(m) ? 0 : cents(m.share);
      const cut = share === 0 ? 0 : dueCents(potCents, m.share);
      out.set(m.personId, cut);
      sum += cut;
      if (share > 0 && (largest === null || share > cents(largest.share))) largest = m;
    }
    if (largest !== null) out.set(largest.personId, (out.get(largest.personId) ?? 0) + potCents - sum);
    return out;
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
      error = 'The pool could not be added: its name must not be blank or already used.';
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
    const personId = Number(chosen[pool.name] ?? '');
    const share = (shares[pool.name] ?? '').trim();
    if (!personId) {
      errors[pool.name] = 'Choose a person.';
      return;
    }
    if (pool.members.some((m) => m.personId === personId)) {
      errors[pool.name] = 'That person is already in the pool.';
      return;
    }
    if (!validShare(share)) {
      errors[pool.name] = 'A share is a percent more than 0.00 and at most 100.00, with up to two decimals.';
      return;
    }
    try {
      pools = await postJson<Pool[]>(`${url}/${encodeURIComponent(pool.name)}/members`, { personId, share });
    } catch {
      errors[pool.name] = 'The member could not be added.';
    }
  }
</script>

<section data-testid="pools">
  <h4>Pools</h4>
  <form data-testid="pool-form" onsubmit={add} oninput={() => (error = '')}>
    <label>Name <input data-testid="pool-form-name" bind:value={name} /></label>
    <button type="submit" data-testid="pool-form-submit" disabled={saving}>Add pool</button>
    {#if error}<p data-testid="pool-form-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="pool-list">
    {#each pools as pool (pool.name)}
      {@const total = totalCents(pool)}
      {@const poolCuts = cuts(pool)}
      <li data-testid={`pool-row-${pool.name}`}>
        <strong data-testid="pool-name">{pool.name}</strong>
        <span>Total share <strong data-testid="pool-total-share">{formatCents(total)}</strong></span>
        <span>Balanced <strong data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</strong></span>
        <ul>
          {#each pool.members as m (m.personId)}
            <li data-testid={`pool-member-${pool.name}-${m.personId}`}>
              <span data-testid="pool-member-name">{m.name}</span>
              <strong data-testid="pool-share">{m.share}</strong>
              <span>Cut <strong data-testid="pool-cut">{poolCuts ? formatCents(poolCuts.get(m.personId) ?? 0) : ''}</strong></span>
              {#if retired(m)}<em>(retired)</em>{/if}
            </li>
          {/each}
        </ul>
        <form
          onsubmit={(e) => {
            e.preventDefault();
            addMember(pool);
          }}
          oninput={() => (errors[pool.name] = '')}
          onchange={() => (errors[pool.name] = '')}
        >
          <select data-testid="pool-member-select" bind:value={chosen[pool.name]}>
            <option value="">Choose a person</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
          </select>
          <label>Share <input data-testid="pool-member-share" bind:value={shares[pool.name]} /></label>
          <button type="submit" data-testid="pool-member-add">Add member</button>
          {#if errors[pool.name]}<p data-testid="pool-error" role="alert">{errors[pool.name]}</p>{/if}
        </form>
      </li>
    {/each}
  </ul>
</section>
