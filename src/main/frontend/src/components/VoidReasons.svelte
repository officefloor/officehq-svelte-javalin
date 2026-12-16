<script lang="ts">
  import { voidReasons, addVoidReason } from '../voidReasons.svelte';

  let { sheet }: { sheet: string } = $props();

  let reason = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addVoidReason(sheet, reason);
      reason = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h3>Void reasons</h3>
  <form data-testid="void-reason-form" onsubmit={submit}>
    <label>Reason <input data-testid="void-reason-text" bind:value={reason} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="void-reason-add" disabled={saving}>Add reason</button>
    {#if error}<p role="alert" data-testid="void-reason-error">{error}</p>{/if}
  </form>
  <ul data-testid="void-reason-list">
    {#each voidReasons.list as r (r)}
      <li data-testid="void-reason-row-{r}">{r}</li>
    {/each}
  </ul>
</section>
