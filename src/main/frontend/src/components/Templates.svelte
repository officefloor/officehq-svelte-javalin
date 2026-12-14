<script lang="ts">
  import { fig } from '../locale.svelte';
  import { templates, saveTemplate } from '../templates.svelte';
  import { validAmount, isCorrection } from '../claims.svelte';

  let { sheet }: { sheet: string } = $props();

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const n = name.trim();
    if (n === '') {
      error = 'Give the template a name.';
      return;
    }
    if (!validAmount(amount)) {
      error = 'An amount is a number with up to two decimals.';
      return;
    }
    if (isCorrection(amount)) {
      error = 'A template cannot hold a negative amount: a correction names the claim it corrects.';
      return;
    }
    saving = true;
    try {
      await saveTemplate(sheet, { name: n, amount: amount.trim(), note });
      name = '';
      amount = '';
      note = '';
    } catch {
      error = 'Could not save that template.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="templates">
  <h3>Claim templates</h3>
  <table data-testid="templates-list">
    <thead><tr><th>Name</th><th>Amount</th><th>Note</th></tr></thead>
    <tbody>
      {#each templates.list as t (t.name)}
        <tr data-testid="template-row-{t.name}">
          <td data-testid="template-name">{t.name}</td>
          <td data-testid="template-amount">{fig(t.amount)}</td>
          <td data-testid="template-note">{t.note}</td>
        </tr>
      {/each}
    </tbody>
  </table>
  <form data-testid="template-form" onsubmit={submit}>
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
    {#if error}<p data-testid="template-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
