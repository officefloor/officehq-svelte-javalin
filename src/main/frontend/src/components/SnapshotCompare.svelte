<script lang="ts">
  import { session } from '../session.svelte';
  import { people, loadPeople, type Person } from '../people.svelte';
  import { money } from '../claims.svelte';
  import { dueTotalOf } from '../totals.svelte';
  import { figure } from '../locale.svelte';
  import { NA } from '../rates.svelte';

  // Compare two snapshot dates: per person, in list order, the due-total of the snapshot written when
  // the sheet's today was changed away from each date (the latest one, when there are several), or the
  // due-total now when the to-date is blank. It records nothing.
  const DATE = /^\d{4}-\d{2}-\d{2}$/;
  let from = $state('');
  let to = $state('');
  let lines = $state<string[]>([]);
  let error = $state('');
  let run = 0; // only the answer to the latest press is shown

  /** The due-total of the person's last snapshot of the day left on `day`; '' when there is none. */
  function snapshotOn(p: Person, day: string): string {
    let found = '';
    for (const line of p.snapshots ?? []) {
      const at = line.indexOf(' ');
      if (line.slice(0, at) === day) found = line.slice(at + 1);
    }
    return found;
  }

  function shownDue(d: number | null): string {
    return d === null ? NA : money(d);
  }

  async function compare(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    const sheet = session.sheet;
    if (!sheet) return;
    const mine = ++run;
    error = '';
    lines = [];
    const f = from.trim() || (session.today ?? '');
    const t = to.trim();
    if (!DATE.test(f) || (t !== '' && !DATE.test(t))) {
      error = 'Type a date as YYYY-MM-DD.';
      return;
    }
    try {
      // The snapshots are re-read from the store: a change of today writes new ones.
      await loadPeople(sheet);
      if (mine !== run || session.sheet !== sheet) return;
      lines = people.list.map((p) => {
        const then = snapshotOn(p, f);
        const now = t === '' ? shownDue(dueTotalOf(p)) : snapshotOn(p, t);
        return [p.name, figure(then), figure(now)].join(' ').trim();
      });
    } catch {
      if (mine === run) error = 'The snapshots could not be read.';
    }
  }
</script>

<section data-testid="snapshot">
  <h2>Compare snapshots</h2>
  <form onsubmit={compare}>
    <label>From <input data-testid="snapshot-from" bind:value={from} oninput={() => (error = '')} placeholder="YYYY-MM-DD" /></label>
    <label>To <input data-testid="snapshot-to" bind:value={to} oninput={() => (error = '')} placeholder="YYYY-MM-DD (blank: now)" /></label>
    <button type="submit" data-testid="snapshot-compare">Compare</button>
  </form>
  {#if error}<p data-testid="snapshot-error" role="alert">{error}</p>{/if}
  <ul data-testid="snapshot-lines">
    {#each lines as line, i (i)}
      <li data-testid="snapshot-line">{line}</li>
    {/each}
  </ul>
</section>
