<script lang="ts">
  import { fig } from '../locale.svelte';
  import { isAmount, isCorrection } from '../api/claims';
  import { saveTemplate, type Template } from '../api/templates';

  // The sheet's claim templates, with the form that saves one (saving a name again replaces it).
  // The list itself is kept by the parent.
  let {
    sheetId,
    templates,
    onsaved,
  }: {
    sheetId: string;
    templates: Template[];
    onsaved: (template: Template) => void;
  } = $props();

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const trimmed = name.trim();
    if (trimmed === '') {
      error = 'A template needs a name.';
      return;
    }
    if (!isAmount(amount)) {
      error = 'An amount is a number with at most two decimals.';
      return;
    }
    if (isCorrection(amount)) {
      error = "A template's amount cannot be negative.";
      return;
    }
    saving = true;
    try {
      onsaved(await saveTemplate(sheetId, { name: trimmed, amount: amount.trim(), note }));
      name = '';
      amount = '';
      note = '';
    } catch {
      error = `Could not save the template ${trimmed}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="templates">
  <h3>Claim templates</h3>

  <form onsubmit={submit}>
    <label>
      Name
      <input data-testid="template-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      Amount
      <input data-testid="template-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} />
    </label>
    <label>
      Note
      <input data-testid="template-form-note" bind:value={note} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="template-form-submit" disabled={saving}>Save template</button>
    {#if error}
      <p role="alert" data-testid="template-form-error">{error}</p>
    {/if}
  </form>

  {#if templates.length > 0}
    <table data-testid="template-list">
      <thead>
        <tr><th>Name</th><th>Amount</th><th>Note</th></tr>
      </thead>
      <tbody>
        {#each templates as t (t.name)}
          <tr data-testid="template-row-{t.name}">
            <td data-testid="template-name">{t.name}</td>
            <td data-testid="template-amount">{fig(t.amount)}</td>
            <td data-testid="template-note">{t.note}</td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}
</section>
