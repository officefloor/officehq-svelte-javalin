<script lang="ts">
  import { session } from '../state/session.svelte';
  import { voidReasons } from '../state/voidReasons.svelte';
  import { addVoidReason, getVoidReasons } from '../api/voidReasons';

  const sheet = session.sheet;

  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    voidReasons.list = [];
    getVoidReasons(sheet).then((r) => (voidReasons.list = r)).catch(() => (error = 'Could not load the void reasons.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const wanted = text.trim();
    if (!wanted) {
      error = 'Type a reason.';
      return;
    }
    if (voidReasons.list.includes(wanted)) {
      error = `${wanted} is already a void reason.`;
      return;
    }
    saving = true;
    try {
      voidReasons.list = await addVoidReason(sheet, wanted);
      text = '';
    } catch {
      error = `Could not add ${wanted}: it may already be a void reason.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h3>Void reasons</h3>
  <ul data-testid="void-reason-list">
    {#each voidReasons.list as r (r)}
      <li data-testid={`void-reason-row-${r}`}>{r}</li>
    {/each}
  </ul>
  <form data-testid="void-reason-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Reason
      <input data-testid="void-reason-text" bind:value={text} />
    </label>
    <button type="submit" data-testid="void-reason-add" disabled={saving}>Add void reason</button>
    {#if error}<p data-testid="void-reason-error" role="alert">{error}</p>{/if}
  </form>
</section>
