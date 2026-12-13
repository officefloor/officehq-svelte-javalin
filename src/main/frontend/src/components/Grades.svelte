<script lang="ts">
  import { session } from '../session.svelte';
  import { GRADES, type Grade } from '../people.svelte';
  import { HttpError } from '../api/http';
  import { grades, isGradeRetired, loadGrades, retireGrade } from '../grades.svelte';

  let grade = $state<Grade>('A');
  let error = $state('');
  // A retire still waiting for its answer: a second press meanwhile is ignored.
  let submitting = false;

  // Every load of a sheet (including re-loading the same one) re-reads its grades.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    error = '';
    loadGrades(sheet).catch(() => (error = 'Could not read the grades on this sheet.'));
  });

  async function retire(): Promise<void> {
    if (submitting) return;
    error = '';
    submitting = true;
    try {
      await retireGrade(grade);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      error = message ? `The grade was not retired: ${message}.` : 'The grade was not retired.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="grades">
  <h2>Grades</h2>
  <p>
    <label>Grade
      <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="grade-retire" onclick={retire}>Retire grade</button>
  </p>
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
  <table>
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each GRADES as g (g)}
        <tr data-testid="grade-row-{g}">
          <td>{g}</td>
          <td data-testid="grade-retired">{grades.sheet && isGradeRetired(g) ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
