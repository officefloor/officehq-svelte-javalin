<script lang="ts">
  import { GRADES, type Grade } from '../state/people.svelte';
  import { retiredGrades, retireGrade } from '../state/retiredGrades.svelte';

  let grade = $state<Grade>('A');
  let error = $state('');
  // A retire waiting for its answer: another press meanwhile is ignored.
  let busy = false;

  async function retire(): Promise<void> {
    if (busy) return;
    error = '';
    busy = true;
    try {
      await retireGrade(grade);
    } catch {
      error = `Could not retire grade ${grade}: it is already retired.`;
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="grades">
  <h2>Grades</h2>

  <table>
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each GRADES as g (g)}
        <tr data-testid="grade-row-{g}">
          <td data-testid="grade-name">{g}</td>
          <td data-testid="grade-retired">{retiredGrades.list.includes(g) ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>

  <label>
    Grade
    <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" onclick={retire}>Retire grade</button>
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
</section>
