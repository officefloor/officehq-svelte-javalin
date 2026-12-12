<script lang="ts">
  import { voidReasons, addVoidReason } from '../state/voidReasons.svelte';

  let text = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const reason = text.trim();
    if (!reason) {
      error = 'Type the void reason.';
      return;
    }
    if (voidReasons.list.some((r) => r.reason === reason)) {
      error = 'That reason is already on the list.';
      return;
    }
    busy = true;
    try {
      await addVoidReason(reason);
      text = '';
    } catch {
      error = 'Could not add the reason: it is blank or already on the list.';
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h2>Void reasons</h2>

  <form data-testid="void-reason-form" onsubmit={submit}>
    <label>
      Reason
      <input type="text" data-testid="void-reason-text" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="void-reason-add">Add reason</button>
    {#if error}<p data-testid="void-reason-error" role="alert">{error}</p>{/if}
  </form>

  <ul data-testid="void-reason-list">
    {#each voidReasons.list as r (r.reason)}
      <li data-testid="void-reason-row-{r.reason}">{r.reason}</li>
    {/each}
  </ul>
</section>
