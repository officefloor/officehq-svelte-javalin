<script lang="ts">
  import { session } from '../session.svelte';
  import { type Grade } from '../people.svelte';
  import { HttpError } from '../api/http';
  import { grades, isGradeRetired, loadGrades, mergeGrade, retireGrade, addGrade, GRADE_CODE } from '../grades.svelte';

  // A new grade's code; a second press while one is being added is ignored.
  let code = $state('');
  let adding = false;

  let grade = $state<Grade>('A');
  let error = $state('');
  // A retire still waiting for its answer: a second press meanwhile is ignored.
  let submitting = false;

  // The merge: everyone on `mergeFrom` today is given `mergeInto`; the last count is gone while one runs.
  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  let merged = $state<number | null>(null);
  let merging = false;

  // Every load of a sheet (including re-loading the same one) re-reads its grades.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    error = '';
    merged = null;
    loadGrades(sheet).catch(() => (error = 'Could not read the grades on this sheet.'));
  });

  async function add(): Promise<void> {
    if (adding) return;
    error = '';
    const g = code.trim();
    if (!GRADE_CODE.test(g)) {
      error = 'A grade must be one to three capital letters.';
      return;
    }
    if (grades.list.includes(g)) {
      error = `The grade ${g} is already a grade.`;
      return;
    }
    adding = true;
    try {
      await addGrade(g);
      code = '';
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      error = message ? `The grade was not added: ${message}.` : 'The grade was not added.';
    } finally {
      adding = false;
    }
  }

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

  async function merge(): Promise<void> {
    if (merging) return;
    error = '';
    merged = null;
    if (mergeFrom === mergeInto) {
      error = 'A grade cannot be merged into itself.';
      return;
    }
    merging = true;
    try {
      merged = await mergeGrade(mergeFrom, mergeInto);
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      error = message ? `The grades were not merged: ${message}.` : 'The grades were not merged.';
    } finally {
      merging = false;
    }
  }
</script>

<section data-testid="grades">
  <h2>Grades</h2>
  <p>
    <label>New grade
      <input data-testid="grade-add-code" placeholder="D" bind:value={code} oninput={() => (error = '')} />
    </label>
    <button type="button" data-testid="grade-add" onclick={add}>Add grade</button>
  </p>
  <p>
    <label>Grade
      <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
        {#each grades.list as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="grade-retire" onclick={retire}>Retire grade</button>
  </p>
  <p>
    <label>Merge
      <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (error = '')}>
        {#each grades.list as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>into
      <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (error = '')}>
        {#each grades.list as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="button" data-testid="grade-merge" onclick={merge}>Merge grade</button>
    {#if merged !== null}Changed <strong data-testid="grade-merged">{merged}</strong>{/if}
  </p>
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
  <table>
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each grades.list as g (g)}
        <tr data-testid="grade-row-{g}">
          <td>{g}</td>
          <td data-testid="grade-retired">{grades.sheet && isGradeRetired(g) ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
