<script lang="ts">
  // The duplicate claims: for each person, date and amount with two or more claims (VOID and
  // DELETED claims left out), one line `<name> <date> <amount> x<count>` — people in list order,
  // then by date, then by amount.
  import { people } from '../state/people.svelte';
  import { claims, cents } from '../state/claims.svelte';

  let shown = $state(false);

  interface Dup {
    key: string;
    text: string;
  }

  const lines = $derived.by<Dup[]>(() => {
    const out: Dup[] = [];
    for (const person of people.list) {
      const groups = new Map<string, { date: string; amount: string; count: number }>();
      for (const c of claims.list) {
        if (c.personId !== person.id || c.status === 'VOID' || c.status === 'DELETED') continue;
        const key = `${c.date}|${cents(c.amount)}`;
        const g = groups.get(key);
        if (g) g.count++;
        else groups.set(key, { date: c.date, amount: c.amount, count: 1 });
      }
      const dups = [...groups.values()]
        .filter((g) => g.count >= 2)
        .sort((a, b) => (a.date < b.date ? -1 : a.date > b.date ? 1 : cents(a.amount) - cents(b.amount)));
      for (const g of dups)
        out.push({
          key: `${person.id}|${g.date}|${g.amount}`,
          text: `${person.name} ${g.date} ${g.amount} x${g.count}`,
        });
    }
    return out;
  });
</script>

<section data-testid="dups">
  <h2>Duplicate claims</h2>
  <button type="button" data-testid="dups-show" onclick={() => (shown = true)}>Show duplicates</button>
  {#if shown}
    <ul>
      {#each lines as line (line.key)}
        <li data-testid="dup-line">{line.text}</li>
      {/each}
    </ul>
  {/if}
</section>
