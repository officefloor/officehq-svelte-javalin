<script lang="ts">
  import { gradeCodes } from '../state/grades.svelte';
  import { fig } from '../state/locale.svelte';
  import { money, type ClaimStatus } from '../api/claims';
  import { type Grade, type Person } from '../api/people';
  import type { Period } from '../api/periods';
  import { voidReasons } from '../state/voidReasons.svelte';
  import { session } from '../state/session.svelte';
  import { compareSheet, type SheetComparison } from '../api/sheets';

  let { people, periods, statuses, tagDue, monthDue, gradeToday, personDue, personActive, periodDue, reviewLateCount, pendingLateCount }: {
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
    /** How many PENDING claims on the sheet are past the pending SLA. */
    pendingLateCount: number;
  } = $props();

  // Per grade: the people on it today, retired people excluded, how many of them are active, and
  // their due-totals (n/a as none).
  let grades = $derived(gradeCodes().map((g) => {
    const on = people.filter((p) => p.retiredFrom === null && gradeToday(p) === g);
    return { grade: g, count: on.length, active: on.filter(personActive).length, due: on.reduce((sum, p) => sum + (personDue(p) ?? 0), 0) };
  }));

  // The sheet comparison: the other sheet's per-grade figures, fetched when Compare is pressed, for
  // the sheet that was showing then.
  let compareId = $state('');
  let compared = $state<{ sheet: string; result: SheetComparison } | null>(null);
  let compareError = $state('');
  let comparing = $state(false);

  // One line per grade of this sheet: its summary due-total, then the other sheet's (0.00 for a
  // grade no one is on there); no lines for a sheet that does not exist.
  let compareLines = $derived(compared && compared.sheet === session.sheet && compared.result.exists
    ? grades.map((g) => `${g.grade} ${fig(money(g.due))} ${fig(money(compared!.result.gradeDue[g.grade] ?? 0))}`)
    : []);

  async function compare(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (comparing) return;
    compareError = '';
    compared = null;
    comparing = true;
    const sheet = session.sheet;
    try {
      compared = { sheet, result: await compareSheet(sheet, compareId.trim()) };
    } catch {
      compareError = 'Could not compare the sheets.';
    } finally {
      comparing = false;
    }
  }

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
  <form data-testid="compare-form" onsubmit={compare}>
    <label>
      Compare with sheet
      <input data-testid="compare-sheet" bind:value={compareId} oninput={() => (compareError = '')} />
    </label>
    <button type="submit" data-testid="compare" disabled={comparing}>Compare</button>
    {#if compareError}<p data-testid="compare-error" role="alert">{compareError}</p>{/if}
    <ul>
      {#each compareLines as line (line)}<li data-testid="compare-line">{line}</li>{/each}
    </ul>
  </form>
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
  <p>Late in pending: <span data-testid="summary-pending-late-count">{pendingLateCount}</span></p>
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
