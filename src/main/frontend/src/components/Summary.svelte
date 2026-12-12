<script lang="ts">
  import { fig } from '../locale.svelte';
  import { CLAIM_STATUSES, countByStatus, formatCents, isReviewLate, isPendingLate, type Claim } from '../api/claims';
  import { session } from '../session.svelte';
  import { gradeOn, type Grade, type Person } from '../api/people';
  import type { Period } from '../api/periods';
  import type { VoidReason } from '../api/voidReasons';
  import { loadGradeDues } from '../api/sheets';

  // The sheet's summary: per grade, the people on it today (retired people excluded) and their
  // due-totals added up; per period, its due-total and its change from the period before it; per status, how many claims have it. Every
  // figure comes from the same workings as the list, passed in by the parent.
  let {
    people,
    claims,
    periods,
    voidReasons,
    today,
    personDue,
    personActive,
    periodDue,
    classicPeriodDue,
    classicDueTotal,
  }: {
    people: Person[];
    claims: Claim[];
    periods: Period[];
    /** The sheet's void reasons, each with how many VOID claims were voided with it. */
    voidReasons: VoidReason[];
    today: string;
    /** A person's due-total in cents, as the list shows it; null for n/a. */
    personDue: (person: Person) => number | null;
    /** Whether a person is active, as the list shows it. */
    personActive: (person: Person) => boolean;
    /** A period's due-total in cents, as the list shows it. */
    periodDue: (period: Period) => number;
    /** A period's classic due-total in cents: its claims counted by their status now; a closed period's fixed figure. */
    classicPeriodDue: (period: Period) => number;
    /** The sheet's classic due-total in cents: everyone's due-total added up, not trimmed. */
    classicDueTotal: number;
  } = $props();

  const byGrade = $derived.by(() => {
    const by = new Map<Grade, { count: number; cents: number; active: number }>(
      session.grades.map((g) => [g, { count: 0, cents: 0, active: 0 }]),
    );
    for (const person of people) {
      if (person.retiredFrom !== null) continue;
      const entry = by.get(gradeOn(person, today));
      if (!entry) continue;
      entry.count += 1;
      entry.cents += personDue(person) ?? 0;
      if (personActive(person)) entry.active += 1;
    }
    return by;
  });

  // Sheet comparison: the id typed, and the other sheet's due-total per grade once read (null while
  // nothing is compared, or the other sheet does not exist: then no lines show).
  let compareId = $state('');
  let compareError = $state('');
  let otherDues = $state<Record<string, string> | null>(null);
  let compareSeq = 0;

  async function compare() {
    const seq = ++compareSeq;
    otherDues = null;
    compareError = '';
    const id = compareId.trim();
    if (id === '') return;
    try {
      const got = await loadGradeDues(id);
      if (seq !== compareSeq) return;
      otherDues = got.exists ? got.gradeDueTotals : null;
    } catch (e) {
      if (seq !== compareSeq) return;
      compareError = e instanceof Error ? e.message : String(e);
    }
  }

  // One line per grade of this sheet: this sheet's summary due-total, then the other sheet's.
  const compareLines = $derived(
    otherDues === null
      ? []
      : session.grades.map(
          (g) => `${g} ${fig(formatCents(byGrade.get(g)?.cents ?? 0))} ${fig(otherDues?.[g] ?? '0.00')}`,
        ),
  );

  // Every status is counted; one no claim has shows 0.
  const byStatus = $derived(countByStatus(claims));

  // How many REVIEW claims are review-late (see isReviewLate).
  const reviewLateCount = $derived(claims.filter((c) => isReviewLate(c, today, session.reviewSla)).length);
  // How many PENDING claims are pending-late (see isPendingLate).
  const pendingLateCount = $derived(claims.filter((c) => isPendingLate(c, today, session.pendingSla)).length);

  const sortedPeriods = $derived([...periods].sort((a, b) => a.from.localeCompare(b.from)));

  // Each period's due-total less the one before it by start date; the earliest has none.
  const periodChanges = $derived(
    sortedPeriods.map((p, i) => (i === 0 ? null : periodDue(p) - periodDue(sortedPeriods[i - 1]))),
  );
</script>

<section data-testid="summary">
  <h3>Summary</h3>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Due</th><th>Active</th></tr></thead>
    <tbody>
      {#each session.grades as g (g)}
        <tr>
          <td>{g}</td>
          <td data-testid="summary-grade-{g}-count">{byGrade.get(g)?.count ?? 0}</td>
          <td data-testid="summary-grade-{g}-due-total">{fig(formatCents(byGrade.get(g)?.cents ?? 0))}</td>
          <td data-testid="summary-grade-{g}-active">{byGrade.get(g)?.active ?? 0}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Period</th><th>Due</th><th>Change</th></tr></thead>
    <tbody>
      {#each sortedPeriods as p, i (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="summary-period-{p.name}-due-total">{fig(formatCents(periodDue(p)))}</td>
          <td data-testid="summary-period-{p.name}-change"
            >{periodChanges[i] === null ? '' : fig(formatCents(periodChanges[i]))}</td
          >
        </tr>
      {/each}
    </tbody>
  </table>
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each CLAIM_STATUSES as s (s)}
        <tr>
          <td>{s}</td>
          <td data-testid="summary-status-{s}-count">{byStatus.get(s) ?? 0}</td>
        </tr>
      {/each}
      <tr>
        <td>Review late</td>
        <td data-testid="summary-review-late-count">{reviewLateCount}</td>
      </tr>
      <tr>
        <td>Pending late</td>
        <td data-testid="summary-pending-late-count">{pendingLateCount}</td>
      </tr>
    </tbody>
  </table>
  <h4>Compare with another sheet</h4>
  <form
    onsubmit={(e) => {
      e.preventDefault();
      compare();
    }}
  >
    <input data-testid="compare-sheet" placeholder="Sheet id" bind:value={compareId} oninput={() => (compareError = '')} />
    <button type="submit" data-testid="compare">Compare</button>
  </form>
  {#if compareError}<p class="error" data-testid="compare-error">{compareError}</p>{/if}
  <ul>
    {#each compareLines as line (line)}
      <li data-testid="compare-line">{line}</li>
    {/each}
  </ul>
  <h4>Classic summary</h4>
  <table data-testid="classic-summary">
    <thead><tr><th>Period</th><th>Due</th></tr></thead>
    <tbody>
      {#each sortedPeriods as p (p.id)}
        <tr>
          <td>{p.name}</td>
          <td data-testid="classic-period-{p.name}-due-total">{fig(formatCents(classicPeriodDue(p)))}</td>
        </tr>
      {/each}
    </tbody>
    <tfoot>
      <tr><td>Sheet</td><td data-testid="classic-due-total">{fig(formatCents(classicDueTotal))}</td></tr>
    </tfoot>
  </table>
  {#if voidReasons.length > 0}
    <table>
      <thead><tr><th>Void reason</th><th>Claims</th></tr></thead>
      <tbody>
        {#each voidReasons as r (r.reason)}
          <tr>
            <td>{r.reason}</td>
            <td data-testid="summary-void-{r.reason}-count">{r.voided}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
