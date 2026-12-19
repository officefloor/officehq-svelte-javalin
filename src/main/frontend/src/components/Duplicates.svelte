<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { cents, money } from '../api/claims';
  import type { Person } from '../api/people';

  let { people }: {
    /** Everyone on the sheet, in list order, with their claims. */
    people: Person[];
  } = $props();

  let shown = $state(false);

  /** Per person (list order), date and amount with two or more claims, VOID and DELETED claims
   *  left out: one line, by date then by amount. */
  let lines = $derived(people.flatMap((p) => {
    const groups = new Map<string, { date: string; amount: number; count: number }>();
    for (const c of p.claims) {
      if (c.status === 'VOID' || c.status === 'DELETED') continue;
      const amount = cents(c.amount);
      const key = `${c.date}|${amount}`;
      const g = groups.get(key);
      if (g) g.count++;
      else groups.set(key, { date: c.date, amount, count: 1 });
    }
    return [...groups.values()]
      .filter((g) => g.count >= 2)
      .sort((a, b) => a.date.localeCompare(b.date) || a.amount - b.amount)
      .map((g) => ({ key: `${p.id}|${g.date}|${g.amount}`, text: `${p.name} ${g.date} ${fig(money(g.amount))} x${g.count}` }));
  }));
</script>

<section data-testid="dups">
  <h2>Duplicate claims</h2>
  <button type="button" data-testid="dups-show" onclick={() => (shown = true)}>Show</button>
  {#if shown}
    {#if lines.length === 0}<p>No duplicate claims.</p>{/if}
    <ul>
      {#each lines as l (l.key)}
        <li data-testid="dup-line">{l.text}</li>
      {/each}
    </ul>
  {/if}
</section>
