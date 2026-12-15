<script lang="ts">
  import { voidReasons, addVoidReason } from '../voidReasons.svelte';

  let text = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    const reason = text.trim();
    if (reason === '') {
      error = 'Type a reason.';
      return;
    }
    if (voidReasons.list.some((v) => v.reason === reason)) {
      error = 'That reason is already on the list.';
      return;
    }
    submitting = true;
    try {
      await addVoidReason(reason);
      text = '';
    } catch {
      error = 'The reason could not be added.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h2>Void reasons</h2>
  <form data-testid="void-reason-form" onsubmit={submit}>
    <label>Reason <input data-testid="void-reason-text" bind:value={text} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="void-reason-add">Add reason</button>
    {#if error}<p data-testid="void-reason-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="void-reasons-list">
    {#each voidReasons.list as v (v.reason)}
      <li data-testid="void-reason-row-{v.reason}">{v.reason}</li>
    {/each}
  </ul>
</section>
