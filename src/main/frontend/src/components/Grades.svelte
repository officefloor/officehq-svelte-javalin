<script lang="ts">
  import { listGrades, mergeGrade, retireGrade, type GradeState } from '../api/grades';
  import { GRADES, type Grade } from '../api/people';

  // The sheet's grades and which are retired, with the select and button that retire one. A retired
  // grade cannot be chosen for a new person or in an edit; the people already on it keep it. The
  // list is read when the sheet is shown.
  let { sheetId }: { sheetId: string } = $props();

  let grades = $state<GradeState[]>(GRADES.map((g) => ({ grade: g, retired: false })));
  let selected = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    const id = sheetId;
    merged = '';
    listGrades(id).then(
      (list) => {
        if (id === sheetId) grades = list;
      },
      () => {},
    );
  });

  // Merging a grade into another: a steward moves everyone on the one onto the other from the
  // sheet's today. The count of people moved is shown once done, and cleared while it runs.
  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  let merged = $state('');

  async function merge(): Promise<void> {
    if (saving) return;
    error = '';
    merged = '';
    const from = mergeFrom;
    const into = mergeInto;
    if (from === into) {
      error = `A grade cannot be merged into itself.`;
      return;
    }
    saving = true;
    try {
      const result = await mergeGrade(sheetId, from, into);
      merged = String(result.moved);
    } catch {
      error = `Could not merge the grade ${from} into ${into}.`;
    } finally {
      saving = false;
    }
  }

  async function retire(): Promise<void> {
    if (saving) return;
    error = '';
    const g = selected;
    if (grades.find((x) => x.grade === g)?.retired) {
      error = `The grade ${g} is already retired.`;
      return;
    }
    saving = true;
    try {
      grades = await retireGrade(sheetId, g);
    } catch {
      error = `Could not retire the grade ${g}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h3>Grades</h3>

  <label>
    Grade
    <select data-testid="grade-retire-select" bind:value={selected} onchange={() => (error = '')}>
      {#each GRADES as g (g)}
        <option value={g}>{g}</option>
      {/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire grade</button>

  <label>
    Merge
    <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (error = '')}>
      {#each GRADES as g (g)}
        <option value={g}>{g}</option>
      {/each}
    </select>
  </label>
  <label>
    into
    <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (error = '')}>
      {#each GRADES as g (g)}
        <option value={g}>{g}</option>
      {/each}
    </select>
  </label>
  <button type="button" data-testid="grade-merge" disabled={saving} onclick={merge}>Merge grade</button>
  <span data-testid="grade-merged">{merged}</span>
  {#if error}
    <p role="alert" data-testid="grade-error">{error}</p>
  {/if}

  <table>
    <thead>
      <tr><th>Grade</th><th>Retired</th></tr>
    </thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr data-testid="grade-row-{g.grade}">
          <td>{g.grade}</td>
          <td data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
