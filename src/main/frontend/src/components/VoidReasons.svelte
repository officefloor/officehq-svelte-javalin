<script lang="ts">
  import { session } from '../session.svelte';
  import { voidReasons, addVoidReason, loadVoidReasons } from '../voidReasons.svelte';

  let text = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // Every load of a sheet (including re-loading the same one) re-reads its void reasons.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    text = '';
    formError = '';
    loadVoidReasons(sheet).catch(() => (formError = 'Could not read the void reasons on this sheet.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const value = text.trim();
    if (!value) {
      formError = 'Give a reason to add.';
      return;
    }
    if (voidReasons.list.some((r) => r.reason === value)) {
      formError = 'That reason is already on the list.';
      return;
    }
    submitting = true;
    try {
      await addVoidReason(value);
      text = '';
    } catch {
      formError = 'Could not add the void reason.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h2>Void reasons</h2>
  <form data-testid="void-reason-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Reason <input data-testid="void-reason-text" bind:value={text} /></label>
    <button type="submit" data-testid="void-reason-add">Add reason</button>
    {#if formError}<p data-testid="void-reason-error" role="alert">{formError}</p>{/if}
  </form>
  <ul data-testid="void-reasons-list">
    {#each voidReasons.list as r (r.reason)}
      <li data-testid="void-reason-row-{r.reason}">{r.reason}</li>
    {/each}
  </ul>
</section>
