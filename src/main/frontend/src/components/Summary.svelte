<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { money, type ClaimStatus } from '../api/claims';
  import { GRADES, type Grade, type Person } from '../api/people';
  import type { Period } from '../api/periods';
  import { voidReasons } from '../state/voidReasons.svelte';

  let { people, periods, statuses, tagDue, monthDue, gradeToday, personDue, personActive, periodDue, reviewLateCount }: {
    /** Everyone on the sheet, retired or not, with their claims. */
    people: Person[];
    periods: Period[];
    /** Every claim on the sheet counted per status. */
    statuses: { status: ClaimStatus; count: number }[];
    /** Per tag ever used on the sheet, sorted: the due-total in cents of the counting claims carrying it. */
    tagDue: { tag: string; due: number }[];
    /** Per calendar month (YYYY-MM) any claim on the sheet is dated in, sorted: the due-total in cents of the counting claims dated in it. */
    monthDue: { month: string; due: number }[];
    /** The grade a person's row shows. */
    gradeToday: (p: Person) => Grade;
    /** A person's due-total in cents as their row shows it; null for n/a. */
    personDue: (p: Person) => number | null;
    /** A period's due-total in cents as its row shows it. */
    periodDue: (p: Period) => number;
    /** Whether a person is active on the sheet's today. */
    personActive: (p: Person) => boolean;
    /** How many REVIEW claims on the sheet are past the review SLA. */
    reviewLateCount: number;
  } = $props();

  // Per grade: the people on it today, retired people excluded, how many of them are active, and
  // their due-totals (n/a as none).
  let grades = $derived(GRADES.map((g) => {
    const on = people.filter((p) => p.retiredFrom === null && gradeToday(p) === g);
    return { grade: g, count: on.length, active: on.filter(personActive).length, due: on.reduce((sum, p) => sum + (personDue(p) ?? 0), 0) };
  }));

  // Per period id: its due-total minus that of the period before it by start date; null for the
  // earliest.
  let periodChange = $derived.by(() => {
    const byStart = [...periods].sort((a, b) => a.from.localeCompare(b.from) || a.id - b.id);
    const change = new Map<number, number | null>();
    byStart.forEach((p, i) => change.set(p.id, i === 0 ? null : periodDue(p) - periodDue(byStart[i - 1])));
    return change;
  });

  // Per reason on the sheet's list: how many VOID claims were voided with it.
  let voidCounts = $derived(voidReasons.list.map((r) => ({
    reason: r,
    count: people.reduce((n, p) => n + p.claims.filter((c) => c.status === 'VOID' && c.voidReason === r).length, 0),
  })));
</script>

<section data-testid="summary">
  <h2>Summary</h2>
  <table>
    <thead><tr><th>Grade</th><th>People</th><th>Active</th><th>Due</th></tr></thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr>
          <td>{g.grade}</td>
          <td data-testid="summary-grade-{g.grade}-count">{g.count}</td>
          <td data-testid="summary-grade-{g.grade}-active">{g.active}</td>
          <td data-testid="summary-grade-{g.grade}-due-total">{fig(money(g.due))}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  {#if periods.length > 0}
    <table>
      <thead><tr><th>Period</th><th>Due</th><th>Change</th></tr></thead>
      <tbody>
        {#each periods as p (p.id)}
          <tr>
            <td>{p.name}</td>
            <td data-testid="summary-period-{p.name}-due-total">{fig(money(periodDue(p)))}</td>
            <td data-testid="summary-period-{p.name}-change">{fig(periodChange.get(p.id) == null ? '' : money(periodChange.get(p.id)!))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  {#if tagDue.length > 0}
    <table>
      <thead><tr><th>Tag</th><th>Due</th></tr></thead>
      <tbody>
        {#each tagDue as t (t.tag)}
          <tr>
            <td>{t.tag}</td>
            <td data-testid="tag-{t.tag}-due-total">{fig(money(t.due))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  {#if monthDue.length > 0}
    <table>
      <thead><tr><th>Month</th><th>Due</th></tr></thead>
      <tbody>
        {#each monthDue as m (m.month)}
          <tr>
            <td>{m.month}</td>
            <td data-testid="month-{m.month}-due-total">{fig(money(m.due))}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
  <table>
    <thead><tr><th>Status</th><th>Claims</th></tr></thead>
    <tbody>
      {#each statuses as s (s.status)}
        <tr>
          <td>{s.status}</td>
          <td data-testid="summary-status-{s.status}-count">{s.count}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <p>Late in review: <span data-testid="summary-review-late-count">{reviewLateCount}</span></p>
  {#if voidCounts.length > 0}
    <table>
      <thead><tr><th>Void reason</th><th>Claims</th></tr></thead>
      <tbody>
        {#each voidCounts as v (v.reason)}
          <tr>
            <td>{v.reason}</td>
            <td data-testid="summary-void-{v.reason}-count">{v.count}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
