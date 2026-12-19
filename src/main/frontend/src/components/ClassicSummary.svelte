<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { money } from '../api/claims';
  import type { Period } from '../api/periods';

  let { periods, periodDue, dueTotal }: {
    periods: Period[];
    /** A period's classic due-total in cents: its claims counted by their status now; a closed
     *  period's figure fixed when it closed. */
    periodDue: (p: Period) => number;
    /** The sheet's due-total in cents with no trimming: everyone's due-total added up. */
    dueTotal: number;
  } = $props();
</script>

<section data-testid="classic-summary">
  <h2>Classic summary</h2>
  <p>Due in total: <span data-testid="classic-due-total">{fig(money(dueTotal))}</span></p>
  {#if periods.length > 0}
    <table>
      <thead><tr><th>Period</th><th>Due</th></tr></thead>
      <tbody>
        {#each periods as p (p.id)}
          <tr>
            <td>{p.name}</td>
            <td data-testid="classic-period-{p.name}-due-total">{fig(money(periodDue(p)))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
