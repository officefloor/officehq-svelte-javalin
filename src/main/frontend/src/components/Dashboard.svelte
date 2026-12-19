<script lang="ts">
  let { steward, pending, review, overdue }: {
    /** Whether the signed-in user is a steward on the sheet (as of the as-of date when one is shown). */
    steward: boolean;
    /** The sheet's PENDING claims. */
    pending: number;
    /** The sheet's REVIEW claims. */
    review: number;
    /** The sheet's overdue claims among those that count. */
    overdue: number;
  } = $props();
</script>

<section data-testid="steward-dashboard">
  <span>Pending <span data-testid="dash-pending-count">{steward ? pending : ''}</span></span>
  <span>Review <span data-testid="dash-review-count">{steward ? review : ''}</span></span>
  <span>Overdue <span data-testid="dash-overdue-count">{steward ? overdue : ''}</span></span>
</section>

<style>
  section {
    display: flex;
    gap: 1rem;
    padding: 0.5rem 0;
  }
</style>
