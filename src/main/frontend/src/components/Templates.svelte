<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { session } from '../state/session.svelte';
  import { templates } from '../state/templates.svelte';
  import { AMOUNT } from '../api/claims';
  import { getTemplates, saveTemplate } from '../api/templates';

  const sheet = session.sheet;

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    templates.list = [];
    getTemplates(sheet).then((t) => (templates.list = t)).catch(() => (error = 'Could not load the templates.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const input = { name: name.trim(), amount: amount.trim(), note: note.trim() };
    if (!input.name) {
      error = 'Type a name.';
      return;
    }
    if (!AMOUNT.test(input.amount)) {
      error = 'Type an amount with up to two decimals, not below zero.';
      return;
    }
    saving = true;
    try {
      templates.list = await saveTemplate(sheet, input);
      name = '';
      amount = '';
      note = '';
    } catch {
      error = `Could not save ${input.name}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="templates">
  <h3>Claim templates</h3>
  <ul data-testid="template-list">
    {#each templates.list as t (t.name)}
      <li data-testid={`template-row-${t.name}`}>
        <span data-testid="template-name">{t.name}</span>:
        <span data-testid="template-amount">{fig(t.amount)}</span>
        <span data-testid="template-note">{t.note}</span>
      </li>
    {/each}
  </ul>
  <form data-testid="template-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Name
      <input data-testid="template-form-name" bind:value={name} />
    </label>
    <label>
      Amount
      <input data-testid="template-form-amount" inputmode="decimal" bind:value={amount} />
    </label>
    <label>
      Note
      <input data-testid="template-form-note" bind:value={note} />
    </label>
    <button type="submit" data-testid="template-form-submit" disabled={saving}>Save template</button>
    {#if error}<p data-testid="template-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
