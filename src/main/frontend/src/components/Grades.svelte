<script lang="ts">
  import { GRADES, people, mergeGrades, type Grade } from '../state/people.svelte';
  import { retiredGrades, retireGrade } from '../state/retiredGrades.svelte';
  import { addGrade } from '../state/sheetGrades.svelte';

  // The add entry: a code of one to three capital letters the sheet does not have yet.
  let code = $state('');
  let adding = false;

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (adding) return;
    error = '';
    const c = code.trim();
    if (!/^[A-Z]{1,3}$/.test(c)) {
      error = 'Type a grade of one to three capital letters.';
      return;
    }
    adding = true;
    try {
      await addGrade(c);
      code = '';
    } catch {
      error = `Could not add grade ${c}: the sheet already has it.`;
    } finally {
      adding = false;
    }
  }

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

  // The merge's choices, and the last merge's count (cleared while the next one runs, and when
  // another sheet is loaded).
  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  let mergedCount = $state<number | null>(null);
  let merging = false;

  $effect(() => {
    void people.sheet;
    mergedCount = null;
  });

  async function merge(): Promise<void> {
    if (merging) return;
    error = '';
    mergedCount = null;
    if (mergeFrom === mergeInto) {
      error = 'Choose two different grades to merge.';
      return;
    }
    merging = true;
    try {
      mergedCount = await mergeGrades(mergeFrom, mergeInto);
    } catch {
      error = `Could not merge grade ${mergeFrom} into ${mergeInto}: only a steward can merge grades.`;
    } finally {
      merging = false;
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

  <form onsubmit={add}>
    <label>
      New grade
      <input data-testid="grade-add-code" placeholder="e.g. D" bind:value={code} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="grade-add">Add grade</button>
  </form>

  <label>
    Grade
    <select data-testid="grade-retire-select" bind:value={grade} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" onclick={retire}>Retire grade</button>

  <label>
    Merge grade
    <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <label>
    into
    <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-merge" onclick={merge}>Merge grades</button>
  {#if mergedCount !== null}<span>Regraded <strong data-testid="grade-merged">{mergedCount}</strong></span>{/if}
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
</section>
