<script lang="ts">
  import { fig } from '../locale.svelte';
  import { CLAIM_STATUSES, countByStatus, formatCents, toCents, type Claim } from '../api/claims';
  import { loadDescendantFigures } from '../api/sheets';
  import { session } from '../session.svelte';
  import { type Grade } from '../api/people';

  // The sheet's header counters, kept in view at all times: everyone on the sheet (retired people
  // included), the claims in each status (as the summary counts them), and the sheet's due-total and
  // overdue-total (as the rollup shows them). The parent passes in the figures it already works out.
  // Beside them, the consolidated figures over the sheet and all its descendants. The people count,
  // due-total, overdue-total, settled-total, open-total and cut total are worked out over the whole tree at once (read from the server):
  // people whose names or aliases match are one person, and the trim leaves out the single highest
  // and lowest person's figure of the tree. The grade and status figures are the sheet's own as shown
  // here, plus each descendant's as that sheet shows it.
  // While an as-of date is set, every sheet of the tree is shown as it stood at the end of that day.
  let {
    sheetId,
    peopleCount,
    claims,
    dueTotal,
    overdueTotal,
    mine,
    myCrewTotal = null,
    watchedDueTotal = '0.00',
    gradeDue,
    settledTotal,
    openTotal,
    cutTotal,
  }: {
    sheetId: string;
    peopleCount: number;
    claims: Claim[];
    /** The sheet's due-total in cents. */
    dueTotal: number;
    /** The sheet's overdue-total in cents. */
    overdueTotal: number;
    /** The signed-in user's own due-total and overdue-total, as shown; null when no one on the sheet has their name. */
    mine: { due: string; overdue: string } | null;
    /** The due-totals of the crews the signed-in user leads, added up, as shown; null when they lead none. */
    myCrewTotal?: string | null;
    /** The due-totals of the people the signed-in user watches, added up, as shown; 0.00 when watching no one. */
    watchedDueTotal?: string;
    /** Per grade, the due-totals in cents of the sheet's people on it (retired people left out), as the summary has them. */
    gradeDue: Map<Grade, number>;
    /** The sheet's settled-total, open-total and cut total in cents, trimmed, as the rollup shows them. */
    settledTotal: number;
    openTotal: number;
    cutTotal: number;
  } = $props();

  const byStatus = $derived(countByStatus(claims));
  // The REVIEW claims assigned to the signed-in user.
  const myReviews = $derived(
    claims.filter((c) => c.status === 'REVIEW' && c.reviewAssigned != null && c.reviewAssigned === session.user.trim()).length,
  );

  // The descendants' part of the consolidated figures; none until read (or when it can not be).
  let below = $state({
    peopleCount: 0,
    dueTotal: 0,
    overdueTotal: 0,
    gradeDue: {} as Record<string, number>,
    statusCounts: {} as Record<string, number>,
  });
  // The tree's people count, due-total and overdue-total; the sheet's own figures until read.
  let tree = $state<{
    sheetId: string;
    asOf: string | null;
    peopleCount: number;
    dueTotal: number;
    overdueTotal: number;
    settledTotal: number;
    openTotal: number;
    cutTotal: number;
  } | null>(null);
  const shownTree = $derived(
    tree && tree.sheetId === sheetId && tree.asOf === (session.asOf ?? null)
      ? tree
      : { peopleCount, dueTotal, overdueTotal, settledTotal, openTotal, cutTotal },
  );

  // Read when the sheet loads, again whenever the as-of date changes, and whenever the sheet's own
  // figures move (they are part of the tree's).
  $effect(() => {
    const id = sheetId;
    const asOf = session.asOf ?? null;
    void [peopleCount, dueTotal, overdueTotal, settledTotal, openTotal, cutTotal, claims];
    let stale = false;
    loadDescendantFigures(id)
      .then((figures) => {
        if (stale) return;
        below = {
          peopleCount: figures.peopleCount,
          dueTotal: toCents(figures.dueTotal),
          overdueTotal: toCents(figures.overdueTotal),
          gradeDue: Object.fromEntries(
            Object.entries(figures.gradeDueTotals ?? {}).map(([g, v]) => [g, toCents(v)]),
          ),
          statusCounts: { ...(figures.statusCounts ?? {}) },
        };
        tree = figures.tree
          ? {
              sheetId: id,
              asOf,
              peopleCount: figures.tree.peopleCount,
              dueTotal: toCents(figures.tree.dueTotal),
              overdueTotal: toCents(figures.tree.overdueTotal),
              settledTotal: toCents(figures.tree.settledTotal),
              openTotal: toCents(figures.tree.openTotal),
              cutTotal: toCents(figures.tree.cutTotal),
            }
          : null;
      })
      .catch(() => {
        // the sheet's own figures stand alone
      });
    return () => {
      stale = true;
    };
  });
</script>

<header data-testid="header-counters" class="counters">
  <span>People <strong data-testid="header-people-count">{peopleCount}</strong></span>
  {#each CLAIM_STATUSES as s (s)}
    <span>{s} <strong data-testid="header-claims-{s}-count">{byStatus.get(s) ?? 0}</strong></span>
  {/each}
  <span>Due <strong data-testid="header-due-total">{fig(formatCents(dueTotal))}</strong></span>
  <span>Overdue <strong data-testid="header-overdue-total">{fig(formatCents(overdueTotal))}</strong></span>
  <span>Mine: due <strong data-testid="my-due-total">{fig(mine?.due ?? '')}</strong>,
    overdue <strong data-testid="my-overdue-total">{fig(mine?.overdue ?? '')}</strong></span>
  <span>My crews: due <strong data-testid="my-crew-due-total">{fig(myCrewTotal ?? '')}</strong></span>
  <span>Watched: due <strong data-testid="watched-due-total">{fig(watchedDueTotal)}</strong></span>
  <span>My reviews <strong data-testid="my-reviews-count">{myReviews}</strong></span>
  <span>Policy version <strong data-testid="policy-version">{session.policyVersions.length}</strong></span>
</header>

<p data-testid="consolidated" class="consolidated">
  With sub-sheets:
  <span>People <strong data-testid="consolidated-people-count">{shownTree.peopleCount}</strong></span>
  <span>Due <strong data-testid="consolidated-due-total">{fig(formatCents(shownTree.dueTotal))}</strong></span>
  <span>Overdue <strong data-testid="consolidated-overdue-total">{fig(formatCents(shownTree.overdueTotal))}</strong></span>
  <span>Settled <strong data-testid="consolidated-settled-total">{fig(formatCents(shownTree.settledTotal))}</strong></span>
  <span>Open <strong data-testid="consolidated-open-total">{fig(formatCents(shownTree.openTotal))}</strong></span>
  <span>Cut <strong data-testid="consolidated-cut-total">{fig(formatCents(shownTree.cutTotal))}</strong></span>
  {#each session.grades as g (g)}
    <span>Grade {g} due <strong data-testid="consolidated-grade-{g}-due-total">{fig(formatCents((gradeDue.get(g) ?? 0) + (below.gradeDue[g] ?? 0)))}</strong></span>
  {/each}
  {#each CLAIM_STATUSES as s (s)}
    <span>{s} <strong data-testid="consolidated-status-{s}-count">{(byStatus.get(s) ?? 0) + (below.statusCounts[s] ?? 0)}</strong></span>
  {/each}
</p>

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
  .consolidated {
    display: flex;
    flex-wrap: wrap;
    gap: 1em;
  }
</style>
