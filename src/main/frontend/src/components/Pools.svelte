<script lang="ts">
  import { pools, addPool, addPoolMember, poolTotalCents, poolCuts, type Pool, type PoolMember } from '../state/pools.svelte';
  import { people, isRetired } from '../state/people.svelte';
  import { settings } from '../state/settings.svelte';

  let name = $state('');
  let formError = $state('');
  let busy = false;

  // Per pool: the chosen person, the typed share and the pool's error.
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});
  const memberBusy = new Set<string>();

  function retired(m: PoolMember): boolean {
    const p = people.list.find((x) => x.id === m.personId);
    return p ? isRetired(p) : m.retired;
  }

  function memberName(m: PoolMember): string {
    return people.list.find((x) => x.id === m.personId)?.name ?? m.name;
  }

  function total(pool: Pool): number {
    return poolTotalCents(pool, retired);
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
      formError = 'That pool is already on the sheet.';
      return;
    }
    busy = true;
    try {
      await addPool(n);
      name = '';
    } catch {
      formError = 'Could not add the pool: it is blank or already on the sheet.';
    } finally {
      busy = false;
    }
  }

  async function addMember(pool: Pool): Promise<void> {
    if (memberBusy.has(pool.name)) return;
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
    const cents = /^\d{1,3}(\.\d{1,2})?$/.test(share) ? Math.round(Number(share) * 100) : NaN;
    if (!(cents > 0 && cents <= 10000)) {
      errors[pool.name] = 'A share is more than 0.00 and at most 100.00, with at most two decimals.';
      return;
    }
    memberBusy.add(pool.name);
    try {
      await addPoolMember(pool.name, personId, share);
      shares[pool.name] = '';
    } catch {
      errors[pool.name] = 'Could not add the member: a bad share, or already in the pool.';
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

  <ul data-testid="pool-list">
    {#each pools.list as pool (pool.name)}
      {@const cuts = poolCuts(pool, settings.values['pot'] ?? '', retired)}
      <li data-testid="pool-row-{pool.name}">
        <strong>{pool.name}</strong>
        — total share <span data-testid="pool-total-share">{(total(pool) / 100).toFixed(2)}</span>,
        balanced <span data-testid="pool-balanced">{total(pool) === 10000 ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (m.personId)}
            <li data-testid="pool-member-{pool.name}-{m.personId}">
              {memberName(m)}: <span data-testid="pool-share">{m.share}</span>{retired(m) ? ' (retired)' : ''}
              — cut <span data-testid="pool-cut">{cuts?.get(m.personId) ?? ''}</span>
            </li>
          {/each}
        </ul>
        <label>
          Person
          <select
            data-testid="pool-member-select"
            bind:value={chosen[pool.name]}
            onchange={() => (errors[pool.name] = '')}
          >
            <option value="">—</option>
            {#each people.list as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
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
        <button type="button" data-testid="pool-member-add" onclick={() => addMember(pool)}>Add member</button>
        {#if errors[pool.name]}<p data-testid="pool-error" role="alert">{errors[pool.name]}</p>{/if}
      </li>
    {/each}
  </ul>
</section>
