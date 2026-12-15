<script lang="ts">
  import { pools, addPool, addPoolMember, type Pool, type PoolMember } from '../pools.svelte';
  import { people } from '../people.svelte';
  import { settings } from '../settings.svelte';

  let name = $state('');
  let formError = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  // The member form of each pool's row, and the error shown on it.
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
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
      formError = 'A pool of that name is already on the sheet.';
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
    const personId = Number(chosen[pool.name] ?? '');
    const share = (shares[pool.name] ?? '').trim();
    if (!personId) {
      rowError = { pool: pool.name, message: 'Choose a person.' };
      return;
    }
    if (pool.members.some((m) => m.personId === personId)) {
      rowError = { pool: pool.name, message: 'That person is already in the pool.' };
      return;
    }
    if (!/^\d+(\.\d{1,2})?$/.test(share) || Number(share) <= 0 || Number(share) > 100) {
      rowError = { pool: pool.name, message: 'A share is more than 0.00 and at most 100.00, with at most two decimals.' };
      return;
    }
    adding = true;
    try {
      await addPoolMember(pool.name, personId, share);
      shares[pool.name] = '';
    } catch {
      rowError = { pool: pool.name, message: 'The member could not be added.' };
    } finally {
      adding = false;
    }
  }

  /** Whether a member is retired: as the people list holds them now, else as the pool was read. */
  function retired(m: PoolMember): boolean {
    const p = people.list.find((x) => x.id === m.personId);
    return p ? p.retiredFrom !== null : m.retired;
  }

  /** The pool's total share in cents, a retired member's share counting as 0.00. */
  function totalCents(pool: Pool): number {
    return pool.members.reduce((t, m) => t + (retired(m) ? 0 : Math.round(Number(m.share) * 100)), 0);
  }

  /** An amount of two decimals as text in cents. */
  function cents(text: string): bigint {
    const [whole, frac = ''] = text.trim().split('.');
    return BigInt(whole || '0') * 100n + BigInt((frac + '00').slice(0, 2));
  }

  /** Cents as an amount of two decimals. */
  function money(c: bigint): string {
    const neg = c < 0n;
    const a = neg ? -c : c;
    return `${neg ? '-' : ''}${a / 100n}.${String(a % 100n).padStart(2, '0')}`;
  }

  /**
   * Each member's cut of the pot (by person id), when the pool is balanced and the sheet has a pot: the pot
   * times their share divided by 100, rounded half to even to the cent; a retired member cuts 0.00. What the
   * cuts leave of the pot goes to the member with the largest share (the earliest added on a tie), so the cuts
   * add up to exactly the pot. Otherwise no member has a cut.
   */
  function cuts(pool: Pool): Map<number, string> {
    const out = new Map<number, string>();
    if (settings.pot === null || totalCents(pool) !== 10000) return out;
    const pot = cents(settings.pot);
    const each = new Map<number, bigint>();
    let sum = 0n;
    let largest: PoolMember | null = null;
    for (const m of pool.members) {
      if (retired(m)) {
        each.set(m.personId, 0n);
        continue;
      }
      const share = cents(m.share);
      const n = pot * share; // the cut in 1/10000 of a cent
      let q = n / 10000n;
      const twice = (n % 10000n) * 2n;
      if (twice > 10000n || (twice === 10000n && q % 2n === 1n)) q += 1n;
      each.set(m.personId, q);
      sum += q;
      if (largest === null || share > cents(largest.share)) largest = m;
    }
    if (largest !== null) each.set(largest.personId, each.get(largest.personId)! + pot - sum);
    for (const [id, c] of each) out.set(id, money(c));
    return out;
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
  <ul data-testid="pools-list">
    {#each pools.list as pool (pool.name)}
      {@const poolCuts = cuts(pool)}
      <li data-testid="pool-row-{pool.name}">
        <strong data-testid="pool-name">{pool.name}</strong>
        Total share <span data-testid="pool-total-share">{(totalCents(pool) / 100).toFixed(2)}</span>
        Balanced <span data-testid="pool-balanced">{totalCents(pool) === 10000 ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (m.personId)}
            <li data-testid="pool-member-{pool.name}-{m.personId}">
              <span data-testid="pool-member-name">{m.name}</span>
              <span data-testid="pool-share">{m.share}</span>{#if retired(m)} (retired){/if}
              Cut <span data-testid="pool-cut">{poolCuts.get(m.personId) ?? ''}</span>
            </li>
          {/each}
        </ul>
        <form onsubmit={(e) => addMember(e, pool)}>
          <label>
            Person
            <select data-testid="pool-member-select" bind:value={chosen[pool.name]} onchange={() => clearRow(pool.name)}>
              <option value="">—</option>
              {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
            </select>
          </label>
          <label>Share <input data-testid="pool-member-share" bind:value={shares[pool.name]} oninput={() => clearRow(pool.name)} /></label>
          <button type="submit" data-testid="pool-member-add">Add member</button>
          {#if rowError?.pool === pool.name}<p data-testid="pool-error" role="alert">{rowError.message}</p>{/if}
        </form>
      </li>
    {/each}
  </ul>
</section>
