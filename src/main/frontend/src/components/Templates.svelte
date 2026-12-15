<script lang="ts">
  import { figure } from '../locale.svelte';
  import { templates, saveTemplate } from '../templates.svelte';
  import { AMOUNT } from '../claims.svelte';

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    const n = name.trim();
    if (n === '') {
      error = 'Type a name.';
      return;
    }
    if (!AMOUNT.test(amount.trim())) {
      error = 'Type an amount of 0 or more with up to two decimals.';
      return;
    }
    submitting = true;
    try {
      await saveTemplate({ name: n, amount: amount.trim(), note });
      name = '';
      amount = '';
      note = '';
    } catch {
      error = 'The template could not be saved.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="templates">
  <h2>Claim templates</h2>
  <form data-testid="template-form" onsubmit={submit}>
    <label>Name <input data-testid="template-form-name" bind:value={name} oninput={() => (error = '')} /></label>
    <label>Amount <input data-testid="template-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} /></label>
    <label>Note <input data-testid="template-form-note" bind:value={note} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="template-form-submit">Save template</button>
    {#if error}<p data-testid="template-form-error" role="alert">{error}</p>{/if}
  </form>
  <table data-testid="templates-list">
    <tbody>
      {#each templates.list as t (t.name)}
        <tr data-testid="template-row-{t.name}">
          <td data-testid="template-name">{t.name}</td>
          <td data-testid="template-amount">{figure(t.amount)}</td>
          <td data-testid="template-note">{t.note}</td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
