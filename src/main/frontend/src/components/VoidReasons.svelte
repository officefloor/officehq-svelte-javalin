<script lang="ts">
  import { addVoidReason, type VoidReason } from '../api/voidReasons';

  // The sheet's void reasons, with the entry that adds one. While the list is not empty, voiding a
  // claim needs a reason chosen from it. The list itself is kept by the parent.
  let {
    sheetId,
    reasons,
    onadded,
  }: {
    sheetId: string;
    reasons: VoidReason[];
    onadded: (reason: VoidReason) => void;
  } = $props();

  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const reason = text.trim().replace(/\s+/g, ' ');
    if (reason === '') {
      error = 'Type a void reason to add.';
      return;
    }
    if (reasons.some((r) => r.reason.toLowerCase() === reason.toLowerCase())) {
      error = `${reason} is already a void reason.`;
      return;
    }
    saving = true;
    try {
      onadded(await addVoidReason(sheetId, reason));
      text = '';
    } catch {
      error = `Could not add ${reason} as a void reason.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h3>Void reasons</h3>

  <form onsubmit={submit}>
    <label>
      Reason
      <input data-testid="void-reason-text" bind:value={text} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="void-reason-add" disabled={saving}>Add reason</button>
    {#if error}
      <p role="alert" data-testid="void-reason-error">{error}</p>
    {/if}
  </form>

  <ul data-testid="void-reason-list">
    {#each reasons as r (r.reason)}
      <li data-testid="void-reason-row-{r.reason}">{r.reason}</li>
    {/each}
  </ul>
</section>
