<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import { templates, saveTemplate } from '../state/templates.svelte';
  import { AMOUNT } from '../state/claims.svelte';
  import { HttpError } from '../api/http';

  let name = $state('');
  let amount = $state('');
  let note = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const n = name.trim();
    const a = amount.trim();
    if (!n) {
      error = 'Type the template name.';
      return;
    }
    if (!AMOUNT.test(a) || Number(a) < 0) {
      error = 'Type an amount of 0 or more with up to two decimals.';
      return;
    }
    busy = true;
    try {
      await saveTemplate(n, a, note.trim());
      name = '';
      amount = '';
      note = '';
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      error = `Could not save the template${title ? `: ${title}` : '.'}`;
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="templates">
  <h2>Claim templates</h2>

  <form data-testid="template-form" onsubmit={submit}>
    <label>
      Name
      <input type="text" data-testid="template-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      Amount
      <input data-testid="template-form-amount" inputmode="decimal" bind:value={amount} oninput={() => (error = '')} />
    </label>
    <label>
      Note
      <input type="text" data-testid="template-form-note" bind:value={note} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="template-form-submit">Save template</button>
    {#if error}<p data-testid="template-form-error" role="alert">{error}</p>{/if}
  </form>

  <table data-testid="template-list">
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
