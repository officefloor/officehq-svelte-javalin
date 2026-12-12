<script lang="ts">
  import { PEOPLE_COLUMNS, setColumnShown, showsColumn } from '../state/columns.svelte';

  let error = $state('');

  async function toggle(column: (typeof PEOPLE_COLUMNS)[number], shown: boolean): Promise<void> {
    error = '';
    try {
      await setColumnShown(column, shown);
    } catch {
      error = 'Could not save the columns.';
    }
  }
</script>

<fieldset data-testid="people-columns">
  <legend>People columns shown</legend>
  {#each PEOPLE_COLUMNS as column (column)}
    <label>
      <input
        type="checkbox"
        data-testid="column-{column}"
        checked={showsColumn(column)}
        onchange={(e) => toggle(column, e.currentTarget.checked)}
      />
      {column}
    </label>
  {/each}
  {#if error}<p data-testid="columns-error" role="alert">{error}</p>{/if}
</fieldset>
