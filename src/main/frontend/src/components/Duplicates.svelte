<script lang="ts">
  import { people } from '../people.svelte';
  import { claimsOf } from '../claims.svelte';
  import { hundredths, showHundredths } from '../rates.svelte';

  // Whether the duplicate claims are shown (the show button reveals them).
  let shown = $state(false);

  // Per person (in list order), the dates and amounts with two or more claims, VOID and DELETED
  // claims left out; by date, then by amount.
  const lines = $derived.by(() => {
    const out: string[] = [];
    for (const p of people.list) {
      const groups = new Map<string, { date: string; cents: bigint; count: number }>();
      for (const c of claimsOf(p.id)) {
        if (c.status === 'VOID' || c.status === 'DELETED') continue;
        const cents = hundredths(c.amount);
        const key = `${c.date} ${cents}`;
        const g = groups.get(key);
        if (g) g.count += 1;
        else groups.set(key, { date: c.date, cents, count: 1 });
      }
      const dups = [...groups.values()]
        .filter((g) => g.count >= 2)
        .sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : a.cents < b.cents ? -1 : a.cents > b.cents ? 1 : 0));
      for (const g of dups) out.push(`${p.name} ${g.date} ${showHundredths(g.cents)} x${g.count}`);
    }
    return out;
  });
</script>

<section data-testid="dups">
  <h2>Duplicate claims</h2>
  <button type="button" data-testid="dups-show" onclick={() => (shown = true)}>Show duplicates</button>
  {#if shown}
    <ul>
      {#each lines as line, i (i)}
        <li data-testid="dup-line">{line}</li>
      {/each}
    </ul>
  {/if}
</section>
