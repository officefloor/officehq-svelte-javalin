<script lang="ts">
  import { fig } from '../locale.svelte';
  import { people, cents, money } from '../people.svelte';

  let shown = $state(false);

  // Per person (list order), then date, then amount: each date and amount carried by two or more
  // of the person's claims, VOID and DELETED claims left out.
  let dups = $derived(
    people.list.flatMap((p) => {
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
        .sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : a.amount - b.amount))
        .map((g) => `${p.name} ${g.date} ${fig(money(g.amount))} x${g.count}`);
    }),
  );
</script>

<section data-testid="dups">
  <h2>Duplicate claims</h2>
  <button type="button" data-testid="dups-show" onclick={() => (shown = true)}>Show duplicates</button>
  {#if shown}
    <ul>
      {#each dups as line (line)}
        <li data-testid="dup-line">{line}</li>
      {/each}
    </ul>
  {/if}
</section>
