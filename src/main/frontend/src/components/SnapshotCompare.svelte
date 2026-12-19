<script lang="ts">
  import { session } from '../state/session.svelte';
  import { compareSnapshots, type SnapshotLine } from '../api/sheets';

  let from = $state('');
  let to = $state('');
  let lines = $state<SnapshotLine[]>([]);
  let error = $state('');
  let busy = $state(false);

  /** A line as shown: the name then each figure, an empty figure leaving no trailing space. */
  function text(line: SnapshotLine): string {
    return [line.name, line.then, line.now].join(' ').trim();
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    lines = [];
    busy = true;
    try {
      lines = await compareSnapshots(session.sheet, from.trim(), to.trim());
    } catch {
      error = 'Could not compare the snapshots.';
    } finally {
      busy = false;
    }
  }
</script>

<form data-testid="snapshot-form" onsubmit={submit}>
  <h2>Compare snapshots</h2>
  <label>
    From
    <input type="date" data-testid="snapshot-from" bind:value={from} oninput={() => (error = '')} />
  </label>
  <label>
    To
    <input type="date" data-testid="snapshot-to" bind:value={to} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="snapshot-compare" disabled={busy}>Compare</button>
  {#if error}<p data-testid="snapshot-error" role="alert">{error}</p>{/if}
  <ul>
    {#each lines as line (line.personId)}<li data-testid="snapshot-line">{text(line)}</li>{/each}
  </ul>
</form>
