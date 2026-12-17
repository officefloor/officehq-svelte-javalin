<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';

  // The sheet's void reasons: while there are any, voiding a claim needs one of them. `loaded`
  // changes on every sheet load, so the list is re-read then; `reasons` is bound by the parent so
  // the claims and the summary use the same list.
  let { sheetId, loaded, reasons = $bindable() }: { sheetId: string; loaded: number; reasons: string[] } = $props();

  let reasonInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    reasons = [];
    error = '';
    getJson<string[]>(`${path}/void-reasons`)
      .then((list) => {
        if (current) reasons = list;
      })
      .catch(() => {
        if (current) error = 'The void reasons could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const reason = reasonInput.trim();
    if (!reason) {
      error = 'Type the void reason.';
      return;
    }
    if (reasons.includes(reason)) {
      error = 'That reason is already on the list.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<{ reason: string }>(`${path}/void-reasons`, { reason });
      if (path === base) {
        reasons = [...reasons, saved.reason];
        reasonInput = '';
      }
    } catch (e) {
      if (path === base) {
        error =
          e instanceof HttpError && e.status === 409
            ? 'That reason is already on the list.'
            : e instanceof HttpError && e.status === 400
            ? 'Type the void reason (at most 200 characters).'
            : 'The void reason could not be added.';
      }
    } finally {
      saving = false;
    }
  }

  const clear = () => (error = '');
</script>

<section data-testid="void-reasons">
  <h3>Void reasons</h3>
  <form data-testid="void-reason-form" onsubmit={submit}>
    <label>
      Reason
      <input data-testid="void-reason-text" bind:value={reasonInput} oninput={clear} />
    </label>
    <button type="submit" data-testid="void-reason-add" disabled={saving}>Add reason</button>
    {#if error}<p data-testid="void-reason-error">{error}</p>{/if}
  </form>
  <ul data-testid="void-reason-list">
    {#each reasons as r (r)}
      <li data-testid="void-reason-row-{r}">{r}</li>
    {/each}
  </ul>
</section>
