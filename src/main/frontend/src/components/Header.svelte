<script lang="ts">
  import { CLAIM_STATUSES, countByStatus, formatCents, type Claim } from '../api/claims';

  // The sheet's header counters, kept in view at all times: everyone on the sheet (retired people
  // included), the claims in each status (as the summary counts them), and the sheet's due-total and
  // overdue-total (as the rollup shows them). The parent passes in the figures it already works out.
  let {
    peopleCount,
    claims,
    dueTotal,
    overdueTotal,
  }: {
    peopleCount: number;
    claims: Claim[];
    /** The sheet's due-total in cents. */
    dueTotal: number;
    /** The sheet's overdue-total in cents. */
    overdueTotal: number;
  } = $props();

  const byStatus = $derived(countByStatus(claims));
</script>

<header data-testid="header-counters" class="counters">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each CLAIM_STATUSES as s (s)}
    <span>{s} <strong data-testid="header-claims-{s}-count">{byStatus.get(s) ?? 0}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{formatCents(dueTotal)}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{formatCents(overdueTotal)}</strong></span>
</header>

<style>
  .counters {
    position: sticky;
    top: 0;
    z-index: 1;
    display: flex;
    flex-wrap: wrap;
    gap: 1em;
    padding: 0.5em 0;
    background: white;
    border-bottom: 1px solid #ccc;
  }
</style>
