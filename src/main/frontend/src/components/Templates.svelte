<script lang="ts" module>
  // A claim template: a claim can be added from it with its amount and note.
  export type Template = { name: string; amount: string; note: string };
</script>

<script lang="ts">
  import { fig, showCents } from '../locale.svelte';
  import { getJson, postJson, HttpError } from '../api/http';
  import { AMOUNT } from '../money';

  // The sheet's claim templates. `loaded` changes on every sheet load, so the list is re-read
  // then; `templates` is bound by the parent so each person's row offers the same list.
  let { sheetId, loaded, templates = $bindable() }: { sheetId: string; loaded: number; templates: Template[] } = $props();

  let nameInput = $state('');
  let amountInput = $state('');
  let noteInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}`);

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    templates = [];
    error = '';
    getJson<Template[]>(`${path}/templates`)
      .then((list) => {
        if (current) templates = list;
      })
      .catch(() => {
        if (current) error = 'The templates could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const name = nameInput.trim();
    if (!name) {
      error = 'Type the template name.';
      return;
    }
    const amount = amountInput.trim();
    // A template's claim has no claim to correct, so its amount is 0.00 or more.
    if (!AMOUNT.test(amount)) {
      error = 'Type an amount of 0.00 or more with up to two decimals.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const saved = await postJson<Template>(`${path}/templates`, { name, amount, note: noteInput });
      if (path === base) {
        templates = [...templates.filter((t) => t.name !== saved.name), saved].sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
        nameInput = '';
        amountInput = '';
        noteInput = '';
      }
    } catch (e) {
      if (path === base) {
        error =
          e instanceof HttpError && e.status === 400
            ? 'Type a name and an amount of 0.00 or more with up to two decimals.'
            : 'The template could not be saved.';
      }
    } finally {
      saving = false;
    }
  }

  const clear = () => (error = '');
</script>

<section data-testid="templates">
  <h3>Claim templates</h3>
  <form data-testid="template-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="template-form-name" bind:value={nameInput} oninput={clear} />
    </label>
    <label>
      Amount
      <input data-testid="template-form-amount" inputmode="decimal" bind:value={amountInput} oninput={clear} />
    </label>
    <label>
      Note
      <input data-testid="template-form-note" bind:value={noteInput} oninput={clear} />
    </label>
    <button type="submit" data-testid="template-form-submit" disabled={saving}>Save template</button>
    {#if error}<p data-testid="template-form-error">{error}</p>{/if}
  </form>
  <ul data-testid="template-list">
    {#each templates as t (t.name)}
      <li data-testid="template-row-{t.name}">
        <span data-testid="template-name">{t.name}</span>
        <span data-testid="template-amount">{fig(t.amount)}</span>
        <span data-testid="template-note">{t.note}</span>
      </li>
    {/each}
  </ul>
</section>
