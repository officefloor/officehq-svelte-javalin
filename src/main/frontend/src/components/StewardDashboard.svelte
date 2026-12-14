<script lang="ts">
  import { stewardDashboard } from '../figures.svelte';
  import { roles } from '../roles.svelte';

  /** Shown only to a user acting as a steward (as of the screen's as-of date, the role they had then). */
  const steward = $derived(roles.mine === 'steward');
  const dash = $derived(stewardDashboard());
</script>

<section data-testid="steward-dashboard">
  <h3>Steward's dashboard</h3>
  <span>Pending <strong data-testid="dash-pending-count">{steward ? dash.pending : ''}</strong></span>
  <span>Review <strong data-testid="dash-review-count">{steward ? dash.review : ''}</strong></span>
  <span>Overdue <strong data-testid="dash-overdue-count">{steward ? dash.overdue : ''}</strong></span>
</section>
