<script lang="ts">
  import { countByStatus, type Claim } from '../api/claims';
  import { loadMyRole } from '../api/settings';
  import { loadDescendantFigures } from '../api/sheets';
  import { session } from '../session.svelte';

  // The steward's dashboard, over the sheet and all its descendants: their PENDING and REVIEW claims
  // (as the header counts them) and their overdue claims that count (as each sheet's rollup counts
  // them). The sheet's own part is worked out here; the descendants' is read from the server. Shown only to a user acting as a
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

  // The descendants' part; nothing until read (or when it can not be).
  let below = $state<{ sheetId: string; asOf: string | null; pending: number; review: number; overdue: number } | null>(null);
  const extra = $derived(
    below && below.sheetId === sheetId && below.asOf === (session.asOf ?? null) ? below : { pending: 0, review: 0, overdue: 0 },
  );

  // Read when the sheet loads, again whenever the as-of date changes, and whenever the sheet's own
  // claims move (a change here can be one of a tree's).
  $effect(() => {
    const id = sheetId;
    const asOf = session.asOf ?? null;
    void claims;
    void overdueCount;
    let stale = false;
    loadDescendantFigures(id)
      .then((f) => {
        if (stale) return;
        below = {
          sheetId: id,
          asOf,
          pending: f.statusCounts?.PENDING ?? 0,
          review: f.statusCounts?.REVIEW ?? 0,
          overdue: f.overdueCount ?? 0,
        };
      })
      .catch(() => {
        // the sheet's own counts stand alone
      });
    return () => {
      stale = true;
    };
  });
</script>

<p data-testid="dashboard" class="dashboard">
  Steward's dashboard:
  <span>Pending <strong data-testid="dash-pending-count">{steward ? (byStatus.get('PENDING') ?? 0) + extra.pending : ''}</strong></span>
  <span>Review <strong data-testid="dash-review-count">{steward ? (byStatus.get('REVIEW') ?? 0) + extra.review : ''}</strong></span>
  <span>Overdue <strong data-testid="dash-overdue-count">{steward ? overdueCount + extra.overdue : ''}</strong></span>
</p>

<style>
  .dashboard {
    display: flex;
    flex-wrap: wrap;
    gap: 1em;
  }
</style>
