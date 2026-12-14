<script lang="ts">
  import { voidReasons, addVoidReason, normaliseReason } from '../voidReasons.svelte';

  let { sheet }: { sheet: string } = $props();

  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const reason = normaliseReason(text);
    if (reason === '') {
      error = 'Type the void reason.';
      return;
    }
    if (voidReasons.list.some((r) => r.reason === reason)) {
      error = 'That reason is already on the list.';
      return;
    }
    saving = true;
    try {
      await addVoidReason(sheet, reason);
      text = '';
    } catch {
      error = 'Could not add that reason: it may already be on the list.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h3>Void reasons</h3>
  <p>While there are any, a claim is voided with one of them.</p>
  <ul data-testid="void-reasons-list">
    {#each voidReasons.list as r (r.reason)}
      <li data-testid="void-reason-row-{r.reason}">{r.reason}</li>
    {/each}
  </ul>
  <form data-testid="void-reason-form" onsubmit={submit}>
    <label>
      Reason
      <input data-testid="void-reason-text" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="void-reason-add" disabled={saving}>Add reason</button>
    {#if error}<p data-testid="void-reason-error" role="alert">{error}</p>{/if}
  </form>
</section>
