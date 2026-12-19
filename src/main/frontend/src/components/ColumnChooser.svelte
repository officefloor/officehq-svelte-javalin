<script lang="ts">
  import { onMount } from 'svelte';
  import { getColumns, saveColumns } from '../api/user';
  import { COLUMNS, columns, shows, type Column } from '../state/columns.svelte';

  let error = $state('');

  onMount(() => {
    getColumns()
      .then((r) => (columns.hidden = r.hidden))
      .catch(() => (error = 'Could not read your columns.'));
  });

  // Saves run one after another, so the store ends with the last choice made.
  let saving: Promise<void> = Promise.resolve();

  function toggle(col: Column, on: boolean): void {
    error = '';
    const rest = columns.hidden.filter((c) => c !== col);
    columns.hidden = on ? rest : [...rest, col];
    const hidden = [...columns.hidden];
    saving = saving.then(() =>
      saveColumns(hidden).then(
        () => {},
        () => { error = 'Could not save your columns.'; },
      ),
    );
  }
</script>

<fieldset>
  <legend>People columns</legend>
  {#each COLUMNS as col (col)}
    <label>
      <input type="checkbox" data-testid="column-{col}" checked={shows(col)}
        onchange={(e) => toggle(col, e.currentTarget.checked)} />
      {col}
    </label>
  {/each}
  {#if error}<span data-testid="columns-error" role="alert">{error}</span>{/if}
</fieldset>
