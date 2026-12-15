<script lang="ts">
  // Compare this sheet with another: per grade of this sheet, its summary due-total and the other sheet's
  // (0.00 for a grade the other has no one on); a sheet that does not exist gives no lines.
  import { getJson } from '../api/http';
  import { people, GRADES } from '../people.svelte';
  import { money, cents } from '../claims.svelte';
  import { gradeOn } from '../rates.svelte';
  import { session, shownToday } from '../session.svelte';
  import { dueTotalOf } from '../totals.svelte';

  type Other = { exists: boolean; gradeDueTotals: Record<string, string> };

  let otherId = $state('');
  let lines = $state<string[]>([]);

  // This sheet's figures as its summary shows them: the people (retired left out) on each grade on its today.
  function ownDue(g: string): number {
    return people.list
      .filter((p) => p.retiredFrom === null && gradeOn(p.grades, shownToday()) === g)
      .reduce((sum, p) => sum + (dueTotalOf(p) ?? 0), 0);
  }

  async function compare(e: SubmitEvent) {
    e.preventDefault();
    lines = [];
    const sheet = session.sheet;
    if (!sheet) return;
    const other = await getJson<Other>(
      `/api/sheets/${encodeURIComponent(sheet)}/compare?other=${encodeURIComponent(otherId.trim())}`
    );
    if (!other.exists) return;
    lines = GRADES.map((g) => `${g} ${money(ownDue(g))} ${money(cents(other.gradeDueTotals[g] ?? '0.00'))}`);
  }
</script>

<section data-testid="compare-section">
  <h2>Compare with another sheet</h2>
  <form onsubmit={compare}>
    <label>Other sheet id <input data-testid="compare-sheet" bind:value={otherId} oninput={() => (lines = [])} /></label>
    <button type="submit" data-testid="compare">Compare</button>
  </form>
  <ul>
    {#each lines as line, i (i)}<li data-testid="compare-line">{line}</li>{/each}
  </ul>
</section>
