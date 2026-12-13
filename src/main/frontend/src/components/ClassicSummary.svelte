<script lang="ts">
  import { formatCents, figure } from '../money';

  let {
    periods,
    dueTotal,
  }: {
    /** Per period: its classic due-total in cents (each claim counted by its status now; a closed period's fixed figure). */
    periods: { name: string; dueTotal: number }[];
    /** The sheet's due-total in cents with no trimming: everyone's due-total added up. */
    dueTotal: number;
  } = $props();
</script>

<section data-testid="classic-summary">
  <h3>Classic summary</h3>
  <table>
    <thead><tr><th>Period</th><th>Due total</th></tr></thead>
    <tbody>
      {#each periods as p (p.name)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="classic-period-{p.name}-due-total">{figure(formatCents(p.dueTotal))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Due total <strong data-testid="classic-due-total">{figure(formatCents(dueTotal))}</strong></p>
</section>
