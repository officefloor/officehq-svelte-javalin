<script lang="ts">
  import { GRADES, type Grade } from '../people.svelte';
  import { grades, isRetired, retireGrade } from '../grades.svelte';

  let grade = $state<Grade>('A');
  let error = $state('');
  let submitting = false; // a retire is waiting for its answer: a second one is dropped

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    if (isRetired(grade)) {
      error = `Grade ${grade} is already retired.`;
      return;
    }
    submitting = true;
    try {
      await retireGrade(grade);
    } catch {
      error = 'The grade could not be retired.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="grades">
  <h2>Grades</h2>
  <table>
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each grades.list as g (g.grade)}
        <tr data-testid="grade-row-{g.grade}">
          <td data-testid="grade-code">{g.grade}</td>
          <td data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <form data-testid="grade-retire-form" onsubmit={submit}>
    <label>Grade
      <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="grade-retire">Retire grade</button>
    {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
  </form>
</section>
