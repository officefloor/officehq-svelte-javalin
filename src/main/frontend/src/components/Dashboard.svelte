<script lang="ts">
  import { getJson } from '../api/http';
  import { session } from '../session.svelte';

  // The steward's dashboard: over the sheet and all its descendants, the count of PENDING claims, of REVIEW claims and of
  // overdue claims that count, each the sheet's own as the rest of the screen shows them plus each descendant's (read from the
  // server, as of the screen's date when one is set). A user
  // who is not a steward sees the cells empty. The role is read from the server with every load, so
  // under an as-of date it is the role the user had then (a delegation in force then included).
  let {
    sheetId,
    loaded,
    statusCounts,
    overdueCount,
  }: {
    sheetId: string;
    loaded: number; // bumped whenever the sheet is (re-)loaded: the role is re-read
    statusCounts: Map<string, number>; // the sheet's own claims by status, as the summary counts them
    overdueCount: number; // the sheet's own overdue claims that count, as the rollup counts them
  } = $props();

  type MyRole = { user: string; role: string };
  let read = $state<{ sheetId: string; asof: string; user: string; role: string } | null>(null);

  $effect(() => {
    void loaded;
    const id = sheetId;
    const asof = session.asof;
    const user = session.user;
    read = null;
    getJson<MyRole>(`/api/sheets/${encodeURIComponent(id)}/my-role`)
      .then((r) => {
        if (id === sheetId) read = { sheetId: id, asof, user, role: r.role };
      })
      .catch(() => {
        // The role could not be read: the cells stay empty.
      });
  });

  type Below = { statusCounts: Record<string, number>; overdueCount: number };
  let below = $state<{ sheetId: string; asof: string; statusCounts: Map<string, number>; overdue: number } | null>(null);

  $effect(() => {
    void loaded;
    const id = sheetId;
    const asof = session.asof;
    below = null;
    getJson<Below>(`/api/sheets/${encodeURIComponent(id)}/consolidated`)
      .then((f) => {
        if (id === sheetId)
          below = {
            sheetId: id,
            asof,
            statusCounts: new Map(Object.entries(f.statusCounts ?? {})),
            overdue: f.overdueCount ?? 0,
          };
      })
      .catch(() => {
        // The descendants could not be read: the cells stay empty.
      });
  });

  const current = $derived(below !== null && below.sheetId === sheetId && below.asof === session.asof ? below : null);
  const count = (status: string) => (statusCounts.get(status) ?? 0) + (current?.statusCounts.get(status) ?? 0);

  const steward = $derived(
    current !== null &&
    read !== null &&
      read.sheetId === sheetId &&
      read.asof === session.asof &&
      read.user === session.user &&
      read.role === 'steward',
  );
</script>

<section data-testid="dashboard">
  <h3>Steward's dashboard</h3>
  <span>Pending: <strong data-testid="dash-pending-count">{steward ? count('PENDING') : ''}</strong></span>
  <span>Review: <strong data-testid="dash-review-count">{steward ? count('REVIEW') : ''}</strong></span>
  <span>Overdue: <strong data-testid="dash-overdue-count">{steward ? overdueCount + (current?.overdue ?? 0) : ''}</strong></span>
</section>

<style>
  section {
    display: flex;
    flex-wrap: wrap;
    gap: 1rem;
    align-items: baseline;
  }
  h3 {
    margin: 0;
    font-size: 1rem;
  }
</style>
