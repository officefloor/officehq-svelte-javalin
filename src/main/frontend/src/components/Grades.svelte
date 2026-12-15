<script lang="ts">
  import { grades, retireGrade, isGradeRetired, mergeGrade, addGrade, sheetGrades, validGradeCode } from '../grades.svelte';
  import { type Grade } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  let chosen = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    mergeError = '';
    addError = '';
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

  let code = $state('');
  let addError = $state('');
  let adding = $state(false);

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (adding) return;
    addError = '';
    error = '';
    mergeError = '';
    const grade = code.trim();
    if (!validGradeCode(grade)) {
      addError = 'A grade is one to three capital letters.';
      return;
    }
    if (sheetGrades().includes(grade)) {
      addError = `${grade} is already a grade.`;
      return;
    }
    adding = true;
    try {
      await addGrade(sheet, grade);
      code = '';
    } catch {
      addError = 'Could not add that grade: it may already be a grade.';
    } finally {
      adding = false;
    }
  }

  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  let mergeError = $state('');
  let merging = $state(false);

  async function merge(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (merging) return;
    mergeError = '';
    error = '';
    addError = '';
    grades.merged = null;
    if (mergeFrom === mergeInto) {
      mergeError = 'Choose two different grades to merge.';
      return;
    }
    merging = true;
    try {
      await mergeGrade(sheet, mergeFrom, mergeInto);
    } catch {
      mergeError = 'Could not merge those grades: only a steward can, and not into a retired grade.';
    } finally {
      merging = false;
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
  <form data-testid="grade-add-form" onsubmit={add}>
    <label>
      New grade
      <input data-testid="grade-add-code" bind:value={code} oninput={() => (addError = '')} maxlength="10" placeholder="e.g. D" />
    </label>
    <button type="submit" data-testid="grade-add" disabled={adding}>Add grade</button>
    {#if addError}<p data-testid="grade-error" role="alert">{addError}</p>{/if}
  </form>
  <form data-testid="grade-retire-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="grade-retire-select" bind:value={chosen} onchange={() => (error = '')}>
        {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="grade-retire" disabled={saving}>Retire grade</button>
    {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
  </form>
  <form data-testid="grade-merge-form" onsubmit={merge}>
    <label>
      Merge grade
      <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (mergeError = '')}>
        {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      into
      <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (mergeError = '')}>
        {#each sheetGrades() as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="grade-merge" disabled={merging}>Merge grades</button>
    {#if grades.merged !== null}<span>Moved <strong data-testid="grade-merged">{grades.merged}</strong></span>{/if}
    {#if mergeError}<p data-testid="grade-error" role="alert">{mergeError}</p>{/if}
  </form>
</section>
