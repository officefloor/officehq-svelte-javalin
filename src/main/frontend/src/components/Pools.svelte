<script lang="ts">
  import { pools, addPool, addPoolMember, parseShare, poolCuts, poolTotal, type Pool } from '../pools.svelte';
  import { people } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let error = $state('');
  let saving = $state(false);

  // Per pool: the member form's chosen person, typed share and error.
  let chosen = $state<Record<string, string>>({});
  let shares = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});
  let adding = $state<Record<string, boolean>>({});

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
    const personId = Number(chosen[pool.name] ?? '');
    if (!personId) {
      errors[pool.name] = 'Choose a person.';
      return;
    }
    const share = parseShare(shares[pool.name] ?? '');
    if (share === null) {
      errors[pool.name] = 'A share is more than 0.00 and at most 100.00, with at most two decimals.';
      return;
    }
    if (pool.members.some((m) => m.personId === personId)) {
      errors[pool.name] = 'That person is already in the pool.';
      return;
    }
    adding[pool.name] = true;
    try {
      await addPoolMember(sheet, pool.name, personId, share);
      shares[pool.name] = '';
    } catch {
      errors[pool.name] = 'Could not add that member.';
    } finally {
      adding[pool.name] = false;
    }
  }
</script>

<section data-testid="pools">
  <h3>Pools</h3>
  <ul data-testid="pools-list">
    {#each pools.list as pool (pool.name)}
      {@const t = poolTotal(pool)}
      {@const cuts = poolCuts(pool)}
      <li data-testid="pool-row-{pool.name}">
        <strong data-testid="pool-name">{pool.name}</strong>
        Total share <span data-testid="pool-total-share">{t.total}</span>
        Balanced <span data-testid="pool-balanced">{t.balanced ? 'yes' : 'no'}</span>
        <ul>
          {#each pool.members as m (m.personId)}
            <li data-testid="pool-member-{pool.name}-{m.personId}">
              <span>{m.name}</span>
              <span data-testid="pool-share">{m.share}</span>
              <span data-testid="pool-cut">{cuts.get(m.personId) ?? ''}</span>
            </li>
          {/each}
        </ul>
        <form onsubmit={(e) => addMember(e, pool)}>
          <select
            data-testid="pool-member-select"
            bind:value={chosen[pool.name]}
            onchange={() => (errors[pool.name] = '')}
          >
            <option value="">Choose a person</option>
            {#each people.list as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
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
          <button type="submit" data-testid="pool-member-add" disabled={adding[pool.name]}>Add member</button>
          {#if errors[pool.name]}<p data-testid="pool-error" role="alert">{errors[pool.name]}</p>{/if}
        </form>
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
