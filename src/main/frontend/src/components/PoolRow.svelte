<script lang="ts">
  import { fig } from '../locale.svelte';
  import { pools, addPoolMember, totalCents, cuts, cutsFor, formatCents, memberKey, type Pool, type MemberChoice } from '../pools.svelte';
  import { people } from '../people.svelte';
  import { periods } from '../periods.svelte';
  import { session } from '../session.svelte';

  let { sheet, pool }: { sheet: string; pool: Pool } = $props();

  // The chosen member: person:<id> or pool:<id>, '' for none.
  let chosen = $state('');
  const choice = $derived<MemberChoice | null>(
    chosen === '' ? null : { kind: chosen.startsWith('pool:') ? 'pool' : 'person', id: Number(chosen.split(':')[1]) }
  );
  let share = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  const total = $derived(totalCents(pool));
  const cutOf = $derived(cuts(pool));
  // Every period that has ended by the sheet's today or is closed, with each member's cut as it
  // stood at its end, or as fixed at closing for a closed period.
  const history = $derived(
    session.today === null
      ? []
      : periods.list
          .filter((p) => p.closed || p.to <= (session.today as string))
          .map((p) => ({ name: p.name, cuts: cutsFor(pool, p) }))
  );

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addPoolMember(sheet, pool, choice, share, from, to);
      share = '';
      from = '';
      to = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<li data-testid="pool-row-{pool.name}">
  <strong data-testid="pool-name">{pool.name}</strong>
  Total share <span data-testid="pool-total-share">{fig(formatCents(total))}</span>
  Balanced <span data-testid="pool-balanced">{total === 10000 ? 'yes' : 'no'}</span>
  <ul>
    {#each pool.members as m (memberKey(m))}
      <li data-testid="pool-member-{pool.name}-{memberKey(m)}">
        <span data-testid="pool-member-name">{m.name}</span>
        <span data-testid="pool-share">{fig(m.share)}</span>
        {#if m.from !== null || m.to !== null}
          <span data-testid="pool-member-dates">{m.from ?? '…'} – {m.to ?? '…'}</span>
        {/if}
        <span data-testid="pool-cut">{fig(cutOf?.get(memberKey(m)) ?? '')}</span>
        {#each history as h (h.name)}
          <span>{h.name}: <span data-testid="pool-cut-{h.name}">{fig(h.cuts?.get(memberKey(m)) ?? '')}</span></span>
        {/each}
      </li>
    {/each}
  </ul>
  {#if pool.crewId === undefined}
  <form onsubmit={submit}>
    <label>
      Member
      <select data-testid="pool-member-select" bind:value={chosen} onchange={() => (error = '')}>
        <option value="">Choose…</option>
        {#each people.list as p (p.id)}
          <option value="person:{p.id}">{p.name}</option>
        {/each}
        {#each pools.list as p (p.id)}
          <option value="pool:{p.id}">pool:{p.name}</option>
        {/each}
      </select>
    </label>
    <label>Share <input data-testid="pool-member-share" bind:value={share} oninput={() => (error = '')} /></label>
    <label>From <input type="date" data-testid="pool-member-from" bind:value={from} oninput={() => (error = '')} /></label>
    <label>To <input type="date" data-testid="pool-member-to" bind:value={to} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="pool-member-add" disabled={saving}>Add member</button>
    {#if error}<p role="alert" data-testid="pool-error">{error}</p>{/if}
  </form>
  {:else}
    <p>The crew {pool.name}: its lead and members at equal shares.</p>
  {/if}
</li>
