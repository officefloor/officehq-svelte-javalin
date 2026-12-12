<script lang="ts">
  import { session } from '../session.svelte';
  import { addGrade, listGrades, mergeGrade, retireGrade, type GradeState } from '../api/grades';
  import { type Grade } from '../api/people';

  // The sheet's grades and which are retired, with the entry and button that add one and the select
  // and button that retire one. A grade added shows in every grade select, the summary and the rates
  // (session.grades). A retired
  // grade cannot be chosen for a new person or in an edit; the people already on it keep it. The
  // list is read when the sheet is shown.
  let { sheetId }: { sheetId: string } = $props();

  let grades = $state<GradeState[]>(session.grades.map((g) => ({ grade: g, retired: false })));
  let code = $state('');
  let selected = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    const id = sheetId;
    merged = '';
    listGrades(id).then(
      (list) => {
        if (id === sheetId) show(list);
      },
      () => {},
    );
  });

  // Merging a grade into another: a steward moves everyone on the one onto the other from the
  // sheet's today. The count of people moved is shown once done, and cleared while it runs.
  let mergeFrom = $state<Grade>('A');
  let mergeInto = $state<Grade>('B');
  let merged = $state('');

  async function merge(): Promise<void> {
    if (saving) return;
    error = '';
    merged = '';
    const from = mergeFrom;
    const into = mergeInto;
    if (from === into) {
      error = `A grade cannot be merged into itself.`;
      return;
    }
    saving = true;
    try {
      const result = await mergeGrade(sheetId, from, into);
      merged = String(result.moved);
    } catch {
      error = `Could not merge the grade ${from} into ${into}.`;
    } finally {
      saving = false;
    }
  }

  /** Shows the grades as the store answered them, and makes them the sheet's grades everywhere. */
  function show(list: GradeState[]): void {
    grades = list;
    session.grades = list.map((g) => g.grade);
  }

  // A grade is a code of one to three capital letters not yet a grade of the sheet.
  async function add(): Promise<void> {
    if (saving) return;
    error = '';
    const g = code.trim();
    if (!/^[A-Z]{1,3}$/.test(g)) {
      error = 'A grade is a code of one to three capital letters.';
      return;
    }
    if (grades.some((x) => x.grade === g)) {
      error = `The grade ${g} is already a grade.`;
      return;
    }
    saving = true;
    try {
      show(await addGrade(sheetId, g));
      code = '';
    } catch {
      error = `Could not add the grade ${g}.`;
    } finally {
      saving = false;
    }
  }

  async function retire(): Promise<void> {
    if (saving) return;
    error = '';
    const g = selected;
    if (grades.find((x) => x.grade === g)?.retired) {
      error = `The grade ${g} is already retired.`;
      return;
    }
    saving = true;
    try {
      show(await retireGrade(sheetId, g));
    } catch {
      error = `Could not retire the grade ${g}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h3>Grades</h3>

  <form onsubmit={(e) => { e.preventDefault(); void add(); }}>
    <label>
      New grade
      <input data-testid="grade-add-code" bind:value={code} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="grade-add" disabled={saving}>Add grade</button>
  </form>

  <label>
    Grade
    <select data-testid="grade-retire-select" bind:value={selected} onchange={() => (error = '')}>
      {#each session.grades as g (g)}
        <option value={g}>{g}</option>
      {/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire grade</button>

  <label>
    Merge
    <select data-testid="grade-merge-from" bind:value={mergeFrom} onchange={() => (error = '')}>
      {#each session.grades as g (g)}
        <option value={g}>{g}</option>
      {/each}
    </select>
  </label>
  <label>
    into
    <select data-testid="grade-merge-into" bind:value={mergeInto} onchange={() => (error = '')}>
      {#each session.grades as g (g)}
        <option value={g}>{g}</option>
      {/each}
    </select>
  </label>
  <button type="button" data-testid="grade-merge" disabled={saving} onclick={merge}>Merge grade</button>
  <span data-testid="grade-merged">{merged}</span>
  {#if error}
    <p role="alert" data-testid="grade-error">{error}</p>
  {/if}

  <table>
    <thead>
      <tr><th>Grade</th><th>Retired</th></tr>
    </thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr data-testid="grade-row-{g.grade}">
          <td>{g.grade}</td>
          <td data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
