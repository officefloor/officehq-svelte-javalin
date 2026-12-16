<script lang="ts">
  import { GRADES } from '../people.svelte';
  import { rates, setRate } from '../rates.svelte';

  let { sheet }: { sheet: string } = $props();

  let grade = $state<string>('A');
  let pct = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    saving = true;
    try {
      await setRate(sheet, grade, pct);
      pct = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p role="alert" data-testid="rate-form-error">{error}</p>{/if}
  </form>

  <ul data-testid="rate-list">
    {#each GRADES as g (g)}
      {@const pct = rates.byGrade[g]}
      <li>
        Grade {g}: <span data-testid="rate-current-{g}">{pct ?? 'n/a'}</span>
        {#if pct !== undefined}
          <span data-testid="rate-row-{g}-start"><span data-testid="rate-pct">{pct}</span>%</span>
        {/if}
      </li>
    {/each}
  </ul>
</section>
