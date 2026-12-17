<script lang="ts">
  import { GRADES } from '../people.svelte';
  import { grades, retireGrade } from '../grades.svelte';

  let { sheet }: { sheet: string } = $props();

  let grade = $state<string>('A');
  let error = $state('');
  let saving = $state(false);

  async function retire(): Promise<void> {
    if (saving) return; // a second press before the first has answered
    error = '';
    saving = true;
    try {
      await retireGrade(sheet, grade);
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h3>Grades</h3>
  <ul data-testid="grade-list">
    {#each grades.list as g (g.grade)}
      <li data-testid="grade-row-{g.grade}">{g.grade} — retired <span data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</span></li>
    {/each}
  </ul>
  <label>Grade
    <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire grade</button>
  {#if error}<p role="alert" data-testid="grade-error">{error}</p>{/if}
</section>
