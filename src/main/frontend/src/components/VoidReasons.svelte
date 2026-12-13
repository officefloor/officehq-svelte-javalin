<script lang="ts">
  import { getJson, postJson } from '../api/http';

  let {
    sheet,
    reasons,
    onchange,
  }: {
    sheet: string;
    /** The sheet's void reasons, in the order they were added. */
    reasons: string[];
    /** The list as loaded or after a reason was added. */
    onchange: (reasons: string[]) => void;
  } = $props();

  let text = $state('');
  let error = $state('');
  let saving = $state(false);

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/void-reasons`);

  $effect(() => {
    const at = url;
    getJson<string[]>(at)
      .then((loaded) => {
        if (at === url) onchange(loaded);
      })
      .catch(() => (error = 'The void reasons could not be loaded.'));
  });

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const reason = text.trim();
    if (reason === '') {
      error = 'Type a reason.';
      return;
    }
    if (reasons.includes(reason)) {
      error = 'That reason is already on the list.';
      return;
    }
    saving = true;
    try {
      onchange(await postJson<string[]>(url, { reason }));
    } catch {
      error = 'The reason could not be added: it must not be blank or already on the list.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="void-reasons">
  <h4>Void reasons</h4>
  <form data-testid="void-reason-form" onsubmit={add} oninput={() => (error = '')}>
    <label>Reason <input data-testid="void-reason-text" bind:value={text} /></label>
    <button type="submit" data-testid="void-reason-add" disabled={saving}>Add reason</button>
    {#if error}<p data-testid="void-reason-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="void-reason-list">
    {#each reasons as r (r)}
      <li data-testid={`void-reason-row-${r}`}>{r}</li>
    {/each}
  </ul>
</section>
