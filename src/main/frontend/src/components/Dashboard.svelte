<script lang="ts">
  import { countByStatus, type Claim } from '../api/claims';
  import { loadMyRole } from '../api/settings';
  import { session } from '../session.svelte';

  // The steward's dashboard: the sheet's PENDING and REVIEW claims (as the header counts them) and
  // its overdue claims that count (as the rollup counts them). Shown only to a user acting as a
  // steward; anyone else sees the cells empty. Under an as-of date, for the role the user had then.
  let {
    sheetId,
    claims,
    overdueCount,
  }: {
    sheetId: string;
    claims: Claim[];
    /** The sheet's overdue claims that count. */
    overdueCount: number;
  } = $props();

  let steward = $state(false);

  // Read when the sheet loads, and again whenever the user or the as-of date changes.
  $effect(() => {
    const id = sheetId;
    void session.user;
    void session.asOf;
    let stale = false;
    steward = false;
    loadMyRole(id)
      .then((r) => {
        if (!stale) steward = r.role === 'steward';
      })
      .catch(() => {
        // not known: the cells stay empty
      });
    return () => {
      stale = true;
    };
  });

  const byStatus = $derived(countByStatus(claims));
</script>

<p data-testid="dashboard" class="dashboard">
  Steward's dashboard:
  <span>Pending <strong data-testid="dash-pending-count">{steward ? (byStatus.get('PENDING') ?? 0) : ''}</strong></span>
  <span>Review <strong data-testid="dash-review-count">{steward ? (byStatus.get('REVIEW') ?? 0) : ''}</strong></span>
  <span>Overdue <strong data-testid="dash-overdue-count">{steward ? overdueCount : ''}</strong></span>
</p>

<style>
  .dashboard {
    display: flex;
    flex-wrap: wrap;
    gap: 1em;
  }
</style>
