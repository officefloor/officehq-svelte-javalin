<script lang="ts" module>
  /** A claim template: a claim made from it takes its amount and note as they are at that moment. */
  export type ClaimTemplate = { name: string; amount: string; note: string };
</script>

<script lang="ts">
  import { putJson, getJson } from '../api/http';
  import { validClaimAmount, figure } from '../money';

  let {
    sheet,
    templates,
    onchange,
  }: {
    sheet: string;
    /** The sheet's templates, in the order they were first saved. */
    templates: ClaimTemplate[];
    /** The list as loaded or after a template was saved. */
    onchange: (templates: ClaimTemplate[]) => void;
  } = $props();

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/templates`);

  $effect(() => {
    const at = url;
    getJson<ClaimTemplate[]>(at)
      .then((loaded) => {
        if (at === url) onchange(loaded);
      })
      .catch(() => (error = 'The templates could not be loaded.'));
  });

  async function save(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (name.trim() === '') {
      error = 'Type a name for the template.';
      return;
    }
    if (!validClaimAmount(amount) || amount.trim().startsWith('-')) {
      error = 'An amount is a number of 0 or more with up to two decimals.';
      return;
    }
    saving = true;
    try {
      onchange(await putJson<ClaimTemplate[]>(url, { name: name.trim(), amount: amount.trim(), note }));
    } catch {
      error = 'The template could not be saved: check its name and amount.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="templates">
  <h4>Claim templates</h4>
  <form data-testid="template-form" onsubmit={save} oninput={() => (error = '')}>
    <label>Name <input data-testid="template-form-name" bind:value={name} /></label>
    <label>Amount <input data-testid="template-form-amount" bind:value={amount} /></label>
    <label>Note <input data-testid="template-form-note" bind:value={note} /></label>
    <button type="submit" data-testid="template-form-submit" disabled={saving}>Save template</button>
    {#if error}<p data-testid="template-form-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="template-list">
    {#each templates as t (t.name)}
      <li data-testid={`template-row-${t.name}`}>
        <span data-testid="template-name">{t.name}</span>
        <span data-testid="template-amount">{figure(t.amount)}</span>
        <span data-testid="template-note">{t.note}</span>
      </li>
    {/each}
  </ul>
</section>
