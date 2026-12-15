<script lang="ts">
  import { grades, retireGrade, isGradeRetired } from '../grades.svelte';
  import { GRADES, type Grade } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  let chosen = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (isGradeRetired(chosen)) {
      error = `Grade ${chosen} is already retired.`;
      return;
    }
    saving = true;
    try {
      await retireGrade(sheet, chosen);
    } catch {
      error = 'Could not retire that grade: it may already be retired.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h3>Grades</h3>
  <p>A retired grade stays with the people on it, but cannot be chosen for anyone again.</p>
  <table>
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each grades.list as g (g.grade)}
        <tr data-testid="grade-row-{g.grade}">
          <td>{g.grade}</td>
          <td data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <form data-testid="grade-retire-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="grade-retire-select" bind:value={chosen} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="grade-retire" disabled={saving}>Retire grade</button>
    {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
  </form>
</section>
