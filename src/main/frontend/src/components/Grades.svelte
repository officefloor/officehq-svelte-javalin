<script lang="ts">
  import { GRADES, type Grade } from '../people.svelte';
  import { grades, isRetired, retireGrade, mergeGrade, addGrade } from '../grades.svelte';

  let grade = $state<Grade>('A');
  let error = $state('');
  let submitting = false; // a retire is waiting for its answer: a second one is dropped
  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  let merged = $state<number | null>(null); // how many people the last merge moved; cleared while one runs
  let merging = false;
  let newCode = $state('');
  let adding = false; // an add is waiting for its answer: a second one is dropped

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (adding) return;
    error = '';
    const code = newCode.trim();
    if (!/^[A-Z]{1,3}$/.test(code)) {
      error = 'A grade is one to three capital letters.';
      return;
    }
    if (grades.list.some((g) => g.grade === code)) {
      error = `Grade ${code} already exists.`;
      return;
    }
    adding = true;
    try {
      await addGrade(code);
      newCode = '';
    } catch {
      error = 'The grade could not be added.';
    } finally {
      adding = false;
    }
  }

  async function merge(event: SubmitEvent): Promise<void> {
    event.preventDefault();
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
    } catch {
      error = 'The grade could not be merged.';
    } finally {
      merging = false;
    }
  }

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
  <form data-testid="grade-add-form" onsubmit={add}>
    <label>New grade <input data-testid="grade-add-code" maxlength="10" bind:value={newCode} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="grade-add">Add grade</button>
  </form>
  <form data-testid="grade-retire-form" onsubmit={submit}>
    <label>Grade
      <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="grade-retire">Retire grade</button>
  </form>
  <form data-testid="grade-merge-form" onsubmit={merge}>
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
    <button type="submit" data-testid="grade-merge">Merge grade</button>
    <span data-testid="grade-merged">{merged ?? ''}</span>
  </form>
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
</section>
