<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { SIGNED_AMOUNT, people, type Template } from '../people.svelte';
  import { postJson } from '../api/http';

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const n = name.trim();
    const a = amount.trim();
    if (n === '') {
      formError = 'Type a name for the template.';
      return;
    }
    // The amounts the claim form takes without a claim it corrects: none negative.
    if (!SIGNED_AMOUNT.test(a) || (a.startsWith('-') && Number(a) !== 0)) {
      formError = 'Type an amount 0.00 or more with up to two decimals.';
      return;
    }
    saving = true;
    try {
      people.templates = await postJson<Template[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/templates`, { name: n, amount: a, note });
      name = '';
      amount = '';
      note = '';
    } catch {
      formError = 'The template could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="templates">
  <h2>Claim templates</h2>
  <table data-testid="templates-list">
    <tbody>
      {#each people.templates as t (t.name)}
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
      <input data-testid="template-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      Amount
      <input data-testid="template-form-amount" bind:value={amount} oninput={() => (formError = '')} />
    </label>
    <label>
      Note
      <input data-testid="template-form-note" bind:value={note} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="template-form-submit" disabled={saving}>Save template</button>
    {#if formError}<p data-testid="template-form-error">{formError}</p>{/if}
  </form>
</section>
