<script lang="ts">
  import { rollover, undoRollover } from '../periods.svelte';

  let { sheet }: { sheet: string } = $props();

  let year = $state('');
  let error = $state('');
  let made = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second press before the first has answered
    error = '';
    made = '';
    saving = true;
    try {
      made = String(await rollover(sheet, year));
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }

  async function undo(): Promise<void> {
    if (saving) return;
    error = '';
    made = '';
    saving = true;
    try {
      await undoRollover(sheet);
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<form data-testid="rollover-form" onsubmit={submit}>
  <label>
    Roll over fiscal year
    <input data-testid="rollover-year" inputmode="numeric" placeholder="YYYY" bind:value={year} oninput={() => (error = '')} />
  </label>
  <button type="submit" data-testid="rollover" disabled={saving}>Roll year over</button>
  <button type="button" data-testid="rollover-undo" disabled={saving} onclick={undo}>Undo last rollover</button>
  <span>made <span data-testid="rollover-made">{made}</span></span>
  {#if error}<p role="alert" data-testid="rollover-error">{error}</p>{/if}
</form>
