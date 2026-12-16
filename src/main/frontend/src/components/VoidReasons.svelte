<script lang="ts">
  import { session } from '../session.svelte';
  import { people, type VoidReason } from '../people.svelte';
  import { postJson } from '../api/http';

  let reason = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const r = reason.trim();
    if (r === '') {
      formError = 'Type the void reason to add.';
      return;
    }
    if (people.voidReasons.some((x) => x.reason === r)) {
      formError = 'That reason is already on the list.';
      return;
    }
    saving = true;
    try {
      people.voidReasons = await postJson<VoidReason[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/void-reasons`, { reason: r });
      reason = '';
    } catch {
      formError = 'The reason could not be added: it may already be on the list.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h2>Void reasons</h2>
  <ul data-testid="void-reasons-list">
    {#each people.voidReasons as r (r.reason)}
      <li data-testid="void-reason-row-{r.reason}">{r.reason}</li>
    {/each}
  </ul>
  <form data-testid="void-reason-form" onsubmit={submit}>
    <label>
      Void reason
      <input data-testid="void-reason-text" bind:value={reason} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="void-reason-add" disabled={saving}>Add reason</button>
    {#if formError}<p data-testid="void-reason-error">{formError}</p>{/if}
  </form>
</section>
