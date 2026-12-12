<script lang="ts">
  // Two snapshot dates compared: per person in list order, `<name> <then> <now>`. `then` is the
  // due-total of the SNAPSHOT written when the sheet's today left the from-date (empty when there
  // is none); `now` likewise for the to-date, or the person's due-total now when it is blank.
  // A line is trimmed, so an empty figure leaves no trailing space.
  import { people, type SnapshotLine } from '../state/people.svelte';
  import { personDue } from '../state/rates.svelte';
  import { session } from '../state/session.svelte';
  import { getJson } from '../api/http';

  let fromInput = $state('');
  let toInput = $state('');
  // The dates of the last comparison pressed, with the snapshot lines by person id as the store
  // held them then; null before the first, and while a comparison is being read.
  let compared = $state<{ from: string; to: string; snaps: Record<string, SnapshotLine[]> } | null>(null);
  let compareError = $state('');
  let seq = 0;

  /** The due-total of the last SNAPSHOT written for the person on leaving `day`; '' when none. */
  function snapshotOn(lines: SnapshotLine[] | undefined, day: string): string {
    if (!day) return '';
    let found = '';
    for (const s of lines ?? []) if (s.day === day) found = s.dueTotal;
    return found;
  }

  const lines = $derived.by(() => {
    if (!compared) return [];
    const { from, to, snaps } = compared;
    return people.list.map((person) => {
      const mine = snaps[String(person.id)];
      const then = snapshotOn(mine, from);
      const now = to ? snapshotOn(mine, to) : personDue(person);
      return { key: person.id, text: [person.name, then, now].join(' ').trim() };
    });
  });

  async function compare(): Promise<void> {
    const from = fromInput.trim();
    const to = toInput.trim();
    const mine = ++seq;
    compared = null;
    compareError = '';
    try {
      const snaps = await getJson<Record<string, SnapshotLine[]>>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/snapshots`,
      );
      if (mine === seq) compared = { from, to, snaps };
    } catch {
      if (mine === seq) compareError = 'Could not read the snapshots.';
    }
  }
</script>

<section data-testid="snapshot-compare-section">
  <h2>Compare snapshots</h2>
  <label>From <input type="date" data-testid="snapshot-from" bind:value={fromInput} /></label>
  <label>To <input type="date" data-testid="snapshot-to" bind:value={toInput} /></label>
  <button type="button" data-testid="snapshot-compare" onclick={compare}>Compare</button>
  {#if compareError}<p data-testid="snapshot-error">{compareError}</p>{/if}
  {#if compared}
    <ul>
      {#each lines as line (line.key)}
        <li data-testid="snapshot-line">{line.text}</li>
      {/each}
    </ul>
  {/if}
</section>
