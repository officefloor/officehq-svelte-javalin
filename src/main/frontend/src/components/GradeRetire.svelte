<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';
  import { grades, type Grade } from './Rates.svelte';

  // The sheet's grades and which are retired. A retired grade cannot be chosen for a new person or
  // in an edit; people already on it keep it. `loaded` changes on every sheet load, so the list is
  // re-read then.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type Row = { grade: Grade; retired: boolean };

  let rows = $state<Row[]>([]);
  let choice = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    rows = [];
    error = '';
    getJson<Row[]>(`${path}/grades`)
      .then((list) => {
        if (current) rows = list;
      })
      .catch(() => {
        if (current) error = 'The grades could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function retire(): Promise<void> {
    if (saving) return;
    error = '';
    const grade = choice;
    if (rows.some((r) => r.grade === grade && r.retired)) {
      error = `Grade ${grade} is already retired.`;
      return;
    }
    const path = base;
    saving = true;
    try {
      await postJson<Row>(`${path}/grades/retire`, { grade });
      if (path === base) rows = rows.map((r) => (r.grade === grade ? { ...r, retired: true } : r));
    } catch (e) {
      if (path === base)
        error =
          e instanceof HttpError && e.status === 409
            ? `Grade ${grade} is already retired.`
            : 'The grade could not be retired.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h3>Grades</h3>
  <label>
    Grade
    <select data-testid="grade-retire-select" bind:value={choice} onchange={() => (error = '')}>
      {#each grades as g (g)}<option value={g}>{g}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire grade</button>
  {#if error}<p data-testid="grade-error">{error}</p>{/if}
  <table data-testid="grade-list">
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each rows as r (r.grade)}
        <tr data-testid="grade-row-{r.grade}">
          <td>{r.grade}</td>
          <td data-testid="grade-retired">{r.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
