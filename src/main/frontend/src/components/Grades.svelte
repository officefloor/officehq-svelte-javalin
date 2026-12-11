<script lang="ts">
  import { listGrades, retireGrade, type GradeState } from '../api/grades';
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
    listGrades(id).then(
      (list) => {
        if (id === sheetId) grades = list;
      },
      () => {},
    );
  });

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
