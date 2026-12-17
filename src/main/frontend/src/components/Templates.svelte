<script lang="ts">
  import { fig } from '../locale.svelte';
  import { templates, saveTemplate } from '../templates.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await saveTemplate(sheet, name, amount, note);
      name = '';
      amount = '';
      note = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="templates">
  <h3>Claim templates</h3>
  <form data-testid="template-form" onsubmit={submit}>
    <label>Name <input data-testid="template-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>Amount <input data-testid="template-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} /></label>
    <label>Note <input data-testid="template-form-note" bind:value={note} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="template-form-submit" disabled={saving}>Save template</button>
    {#if error}<p role="alert" data-testid="template-form-error">{error}</p>{/if}
  </form>
  <ul data-testid="template-list">
    {#each templates.list as t (t.name)}
      <li data-testid="template-row-{t.name}">
        <span data-testid="template-name">{t.name}</span>
        <span data-testid="template-amount">{fig(t.amount)}</span>
        <span data-testid="template-note">{t.note}</span>
      </li>
    {/each}
  </ul>
</section>
