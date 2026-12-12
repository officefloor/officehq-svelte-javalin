<script lang="ts">
  // The steward's dashboard: how many claims wait on a steward (PENDING, REVIEW) and how many
  // overdue claims count, over the sheet. Each figure is worked out by the same function as the
  // summary's status counts and the rollup's overdue count. A user who is not a steward (on the
  // date the figures are for: under an as-of date, the role they had then) sees the cells empty.
  import { people } from '../state/people.svelte';
  import { statusCounts } from '../state/claims.svelte';
  import { overdueCount } from '../state/rates.svelte';
  import { session } from '../state/session.svelte';
  import { roleOf } from '../state/settings.svelte';

  const steward = $derived(session.user !== '' && roleOf(session.user) === 'steward');
  const byStatus = $derived(statusCounts());
  const countOf = (status: string) => byStatus.find((s) => s.status === status)?.count ?? 0;
</script>

<section data-testid="dashboard">
  <h2>Steward dashboard</h2>
  <span>PENDING <strong data-testid="dash-pending-count">{steward ? countOf('PENDING') : ''}</strong></span>
  <span>REVIEW <strong data-testid="dash-review-count">{steward ? countOf('REVIEW') : ''}</strong></span>
  <span>Overdue <strong data-testid="dash-overdue-count">{steward ? overdueCount(people.list) : ''}</strong></span>
</section>

<style>
  section {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    align-items: baseline;
  }
</style>
