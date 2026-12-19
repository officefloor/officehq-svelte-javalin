<script lang="ts">
  import { session } from '../state/session.svelte';
  import { GRADES, type Grade } from '../api/people';
  import { getGrades, mergeGrade, retireGrade, type GradeState } from '../api/grades';

  const sheet = session.sheet;

  let grades = $state<GradeState[]>([]);
  let selected = $state<Grade>(GRADES[0]);
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    getGrades(sheet).then((g) => (grades = g)).catch(() => (error = 'Could not load the grades.'));
  });

  let mergeFrom = $state<Grade>(GRADES[0]);
  let mergeInto = $state<Grade>(GRADES[1]);
  /** How many people the last merge moved; cleared while the next one runs. */
  let merged = $state<number | null>(null);

  async function merge(): Promise<void> {
    if (saving) return;
    error = '';
    merged = null;
    const from = mergeFrom;
    const into = mergeInto;
    if (from === into) {
      error = 'A grade cannot be merged into itself.';
      return;
    }
    saving = true;
    try {
      const result = await mergeGrade(sheet, from, into);
      merged = result.merged;
    } catch {
      error = `Could not merge grade ${from} into ${into}: only a steward may merge grades.`;
    } finally {
      saving = false;
    }
  }

  async function retire(): Promise<void> {
    if (saving) return;
    error = '';
    merged = null;
    const grade = selected;
    if (grades.find((g) => g.grade === grade)?.retired) {
      error = `Grade ${grade} is already retired.`;
      return;
    }
    saving = true;
    try {
      grades = await retireGrade(sheet, grade);
    } catch {
      error = `Could not retire grade ${grade}: it may already be retired.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h3>Grades</h3>
  <ul>
    {#each grades as g (g.grade)}
      <li data-testid={`grade-row-${g.grade}`}>
        {g.grade} — retired <span data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</span>
      </li>
    {/each}
  </ul>
  <label>
    Grade
    <select data-testid="grade-retire-select" bind:value={selected} onchange={() => (error = '')}>
      {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire grade</button>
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
  <button type="button" data-testid="grade-merge" disabled={saving} onclick={merge}>Merge</button>
  moved <span data-testid="grade-merged">{merged ?? ''}</span>
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
</section>
