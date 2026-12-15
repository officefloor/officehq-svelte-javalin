<script lang="ts">
  // The steward's dashboard: counts over the sheet, shown only to a user acting as a steward.
  import { stewardDashboard } from '../totals.svelte';

  const dash = $derived(stewardDashboard());
</script>

<section data-testid="steward-dashboard">
  <h2>Steward dashboard</h2>
  <span>Pending <strong data-testid="dash-pending-count">{dash?.pending ?? ''}</strong></span>
  <span>Review <strong data-testid="dash-review-count">{dash?.review ?? ''}</strong></span>
  <span>Overdue <strong data-testid="dash-overdue-count">{dash?.overdue ?? ''}</strong></span>
</section>
