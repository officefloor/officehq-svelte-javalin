<script lang="ts">
  import { fig } from '../locale.svelte';
  import { money } from '../claims.svelte';
  import { classicPeriodDueCents, classicSheetDueCents } from '../figures.svelte';
  import { people } from '../people.svelte';
  import { periods } from '../periods.svelte';

  /** Per period: its due-total counting each claim by its status now (fixed once closed). */
  const periodRows = $derived(periods.list.map((p) => ({ p, due: classicPeriodDueCents(p, people.list) })));

  /** The sheet's due-total with no trimming. */
  const total = $derived(classicSheetDueCents());
</script>

<section data-testid="classic-summary">
  <h3>Classic summary</h3>
  <table data-testid="classic-periods">
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each periodRows as { p, due } (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="classic-period-{p.name}-due-total">{fig(money(due))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Due total: <span data-testid="classic-due-total">{fig(money(total))}</span></p>
</section>
