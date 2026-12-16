<script lang="ts">
  import { COLUMNS, setColumn, shows, type Column } from '../columns.svelte';

  let error = $state('');

  async function toggle(column: Column, event: Event): Promise<void> {
    error = '';
    try {
      await setColumn(column, (event.currentTarget as HTMLInputElement).checked);
    } catch {
      error = 'The column choice could not be saved.';
    }
  }
</script>

<fieldset data-testid="columns-chooser">
  <legend>Columns shown</legend>
  {#each COLUMNS as column (column)}
    <label>
      <input type="checkbox" data-testid="column-{column}" checked={shows(column)} onchange={(e) => toggle(column, e)} />
      {column}
    </label>
  {/each}
  {#if error}<p data-testid="columns-error">{error}</p>{/if}
</fieldset>
