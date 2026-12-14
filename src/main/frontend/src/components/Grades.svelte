<script lang="ts">
  import { getJson, postJson } from '../api/http';

  type Grade = { grade: string; retired: boolean };

  let { sheet }: { sheet: string } = $props();

  let grades = $state<Grade[]>([]);
  let choice = $state('');
  let error = $state('');
  let saving = $state(false);

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/grades`);

  $effect(() => {
    const at = url;
    getJson<Grade[]>(at)
      .then((loaded) => {
        if (at === url) grades = loaded;
      })
      .catch(() => (error = 'The grades could not be loaded.'));
  });

  async function retire(): Promise<void> {
    if (saving) return;
    error = '';
    if (choice === '') {
      error = 'Choose a grade to retire.';
      return;
    }
    saving = true;
    try {
      grades = await postJson<Grade[]>(`${url}/retire`, { grade: choice });
    } catch {
      error = 'The grade could not be retired: it may already be retired.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="grades">
  <h4>Grades</h4>
  <table>
    <thead><tr><th>Grade</th><th>Retired</th></tr></thead>
    <tbody>
      {#each grades as g (g.grade)}
        <tr data-testid={`grade-row-${g.grade}`}>
          <td data-testid="grade-code">{g.grade}</td>
          <td data-testid="grade-retired">{g.retired ? 'yes' : 'no'}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <label>
    Retire grade
    <select data-testid="grade-retire-select" bind:value={choice} onchange={() => (error = '')}>
      <option value="">—</option>
      {#each grades as g (g.grade)}<option value={g.grade}>{g.grade}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="grade-retire" disabled={saving} onclick={retire}>Retire</button>
  {#if error}<p data-testid="grade-error" role="alert">{error}</p>{/if}
</section>
