<script lang="ts">
  import { GRADES } from '../people.svelte';
  import { grades, addGrade, retireGrade, mergeGrade } from '../grades.svelte';

  let { sheet }: { sheet: string } = $props();

  let grade = $state<string>('A');
  let error = $state('');
  let saving = $state(false);

  // Adding a grade: a code of one to three capital letters not yet a grade.
  let code = $state('');
  let adding = $state(false);

  async function add(): Promise<void> {
    if (adding) return; // a second press before the first has answered
    error = '';
    adding = true;
    try {
      await addGrade(sheet, code);
      code = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      adding = false;
    }
  }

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

  // Merging a grade into another, and how many people the last press moved (cleared while the next runs).
  let mergeFrom = $state<string>('A');
  let mergeInto = $state<string>('B');
  let merged = $state<number | null>(null);
  let merging = $state(false);

  async function merge(): Promise<void> {
    if (merging) return; // a second press before the first has answered
    error = '';
    merged = null;
    merging = true;
    try {
      merged = await mergeGrade(sheet, mergeFrom, mergeInto);
    } catch (e) {
      error = (e as Error).message;
    } finally {
      merging = false;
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
  <label>New grade
    <input data-testid="grade-add-code" placeholder="e.g. D" bind:value={code} oninput={() => (error = '')} />
  </label>
  <button type="button" data-testid="grade-add" disabled={adding} onclick={add}>Add grade</button>
  <label>Grade
    <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire grade</button>
  <label>Merge
    <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <label>into
    <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-merge" disabled={merging} onclick={merge}>Merge grade</button>
  {#if merged !== null}<span>moved <span data-testid="grade-merged">{merged}</span></span>{/if}
  {#if error}<p role="alert" data-testid="grade-error">{error}</p>{/if}
</section>
