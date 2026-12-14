<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';

  type Grade = { grade: string; retired: boolean };

  let { sheet, onmerged }: { sheet: string; onmerged?: () => void | Promise<void> } = $props();

  let grades = $state<Grade[]>([]);
  let choice = $state('');
  let error = $state('');
  let saving = $state(false);
  let mergeFrom = $state('');
  let mergeInto = $state('');
  let merged = $state<number | null>(null);
  let merging = $state(false);

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/grades`);

  $effect(() => {
    const at = url;
    getJson<Grade[]>(at)
      .then((loaded) => {
        if (at === url) grades = loaded;
      })
      .catch(() => (error = 'The grades could not be loaded.'));
  });

  async function retire(): Promise<void> {
    if (saving) return;
    error = '';
    if (choice === '') {
      error = 'Choose a grade to retire.';
      return;
    }
    saving = true;
    try {
      grades = await postJson<Grade[]>(`${url}/retire`, { grade: choice });
    } catch {
      error = 'The grade could not be retired: it may already be retired.';
    } finally {
      saving = false;
    }
  }

  /** Merge one grade into another: everyone on the merged grade today is given the other from today. */
  async function merge(): Promise<void> {
    if (merging) return;
    merged = null;
    error = '';
    if (mergeFrom === '' || mergeInto === '' || mergeFrom === mergeInto) {
      error = 'Choose two different grades to merge.';
      return;
    }
    merging = true;
    try {
      const result = await postJson<{ merged: number }>(`${url}/merge`, { from: mergeFrom, into: mergeInto });
      await onmerged?.();
      merged = result.merged;
    } catch (err) {
      error = err instanceof HttpError && err.status === 403
        ? 'Only a steward can merge grades.'
        : 'The grade could not be merged.';
    } finally {
      merging = false;
    }
  }
</script>

<section data-testid="grades">
  <h4>Grades</h4>
  <table>
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr data-testid={`grade-row-${g.grade}`}>
          <td data-testid="grade-code">{g.grade}</td>
          <td data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <label>
    Retire grade
    <select data-testid="grade-retire-select" bind:value={choice} onchange={() => (error = '')}>
      <option value="">—</option>
      {#each grades as g (g.grade)}<option value={g.grade}>{g.grade}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire</button>
  <label>
    Merge grade
    <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (error = '')}>
      <option value="">—</option>
      {#each grades as g (g.grade)}<option value={g.grade}>{g.grade}</option>{/each}
    </select>
  </label>
  <label>
    into
    <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (error = '')}>
      <option value="">—</option>
      {#each grades as g (g.grade)}<option value={g.grade}>{g.grade}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-merge" disabled={merging} onclick={merge}>Merge</button>
  <span>Merged <strong data-testid="grade-merged">{merged ?? ''}</strong></span>
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
</section>
