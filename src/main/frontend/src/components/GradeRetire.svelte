<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';
  import { grades, type Grade } from './Rates.svelte';
  import { setGrades, addGrade } from '../grades.svelte';

  // The sheet's grades and which are retired. A retired grade cannot be chosen for a new person or
  // in an edit; people already on it keep it. `loaded` changes on every sheet load, so the list is
  // re-read then.
  // A steward merges a grade into another: everyone on the merged grade today is moved to the other,
  // retroactively (all their records on the merged grade); `onmerged` hands back those people as they now are.
  let {
    sheetId,
    loaded,
    onmerged,
  }: { sheetId: string; loaded: number; onmerged?: (people: unknown[]) => void } = $props();

  type Row = { grade: Grade; retired: boolean };

  let rows = $state<Row[]>([]);
  let choice = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);
  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  // How many people the last merge regraded; null until one is done (and while one runs).
  let merged = $state<number | null>(null);
  // The code typed to add a grade: one to three capital letters not yet a grade.
  let newCode = $state('');

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    rows = [];
    error = '';
    merged = null;
    getJson<Row[]>(`${path}/grades`)
      .then((list) => {
        if (current) {
          rows = list;
          setGrades(list.map((r) => r.grade));
        }
      })
      .catch(() => {
        if (current) error = 'The grades could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function retire(): Promise<void> {
    if (saving) return;
    error = '';
    const grade = choice;
    if (rows.some((r) => r.grade === grade && r.retired)) {
      error = `Grade ${grade} is already retired.`;
      return;
    }
    const path = base;
    saving = true;
    try {
      await postJson<Row>(`${path}/grades/retire`, { grade });
      if (path === base) rows = rows.map((r) => (r.grade === grade ? { ...r, retired: true } : r));
    } catch (e) {
      if (path === base)
        error =
          e instanceof HttpError && e.status === 409
            ? `Grade ${grade} is already retired.`
            : 'The grade could not be retired.';
    } finally {
      saving = false;
    }
  }

  async function add(): Promise<void> {
    if (saving) return;
    error = '';
    const grade = newCode.trim();
    if (!/^[A-Z]{1,3}$/.test(grade)) {
      error = 'Type a grade as one to three capital letters.';
      return;
    }
    if (rows.some((r) => r.grade === grade)) {
      error = `Grade ${grade} is already a grade.`;
      return;
    }
    const path = base;
    saving = true;
    try {
      const row = await postJson<Row>(`${path}/grades`, { grade });
      if (path !== base) return;
      if (!rows.some((r) => r.grade === row.grade)) rows = [...rows, row];
      addGrade(row.grade);
      newCode = '';
    } catch (e) {
      if (path === base)
        error =
          e instanceof HttpError && e.status === 409
            ? `Grade ${grade} is already a grade.`
            : 'The grade could not be added.';
    } finally {
      saving = false;
    }
  }

  async function merge(): Promise<void> {
    if (saving) return;
    error = '';
    merged = null;
    const from = mergeFrom;
    const into = mergeInto;
    if (from === into) {
      error = 'A grade cannot be merged into itself.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const result = await postJson<{ merged: number; people: unknown[] }>(`${path}/grades/merge`, { from, into });
      if (path !== base) return;
      merged = result.merged;
      onmerged?.(result.people);
    } catch (e) {
      if (path === base)
        error =
          e instanceof HttpError && e.status === 403
            ? 'Only a steward can merge grades.'
            : 'The grade could not be merged.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h3>Grades</h3>
  <label>
    New grade
    <input data-testid="grade-add-code" bind:value={newCode} oninput={() => (error = '')} />
  </label>
  <button type="button" data-testid="grade-add" disabled={saving} onclick={add}>Add grade</button>
  <label>
    Grade
    <select data-testid="grade-retire-select" bind:value={choice} onchange={() => (error = '')}>
      {#each grades as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire grade</button>
  <label>
    Merge grade
    <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (error = '')}>
      {#each grades as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <label>
    into
    <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (error = '')}>
      {#each grades as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-merge" disabled={saving} onclick={merge}>Merge grade</button>
  <span data-testid="grade-merged">{merged ?? ''}</span>
  {#if error}<p data-testid="grade-error">{error}</p>{/if}
  <table data-testid="grade-list">
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each rows as r (r.grade)}
        <tr data-testid="grade-row-{r.grade}">
          <td>{r.grade}</td>
          <td data-testid="grade-retired">{r.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
