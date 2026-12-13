<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { AMOUNT } from '../claims.svelte';
  import { templates, saveTemplate, loadTemplates } from '../templates.svelte';

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // Every load of a sheet (including re-loading the same one) re-reads its templates.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    name = '';
    amount = '';
    note = '';
    formError = '';
    loadTemplates(sheet).catch(() => (formError = 'Could not read the claim templates on this sheet.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const input = { name: name.trim(), amount: amount.trim(), note: note.trim() };
    if (!input.name) {
      formError = 'Give the template a name.';
      return;
    }
    if (!input.amount) {
      formError = 'An amount is required.';
      return;
    }
    if (!AMOUNT.test(input.amount)) {
      formError = 'The amount must be a number with up to two decimals.';
      return;
    }
    submitting = true;
    try {
      await saveTemplate(input);
      name = '';
      amount = '';
      note = '';
    } catch {
      formError = 'Could not save the template.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="templates">
  <h2>Claim templates</h2>
  <form data-testid="template-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Name <input data-testid="template-form-name" bind:value={name} /></label>
    <label>Amount <input data-testid="template-form-amount" inputmode="decimal" bind:value={amount} /></label>
    <label>Note <input data-testid="template-form-note" bind:value={note} /></label>
    <button type="submit" data-testid="template-form-submit">Save template</button>
    {#if formError}<p data-testid="template-form-error" role="alert">{formError}</p>{/if}
  </form>
  <ul data-testid="templates-list">
    {#each templates.list as t (t.name)}
      <li data-testid="template-row-{t.name}">
        <span data-testid="template-name">{t.name}</span>
        <span data-testid="template-amount">{fig(t.amount)}</span>
        <span data-testid="template-note">{t.note}</span>
      </li>
    {/each}
  </ul>
</section>
