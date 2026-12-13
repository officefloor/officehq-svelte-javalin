<script lang="ts">
  import { session } from '../session.svelte';
  import { people } from '../people.svelte';
  import { crews, addCrew, loadCrews } from '../crews.svelte';
  import { pools } from '../pools.svelte';
  import CrewRow from './CrewRow.svelte';

  let name = $state('');
  let lead = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // Every load of a sheet (including re-loading the same one) re-reads its crews.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    name = '';
    lead = '';
    formError = '';
    loadCrews(sheet).catch(() => (formError = 'Could not read the crews on this sheet.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const input = name.trim();
    if (!input) {
      formError = 'Give the crew a name.';
      return;
    }
    if (crews.list.some((c) => c.name === input)) {
      formError = 'A crew of that name is already on the sheet.';
      return;
    }
    if (pools.list.some((p) => p.name === input)) {
      formError = 'A pool of that name is already on the sheet.';
      return;
    }
    if (!lead) {
      formError = 'Choose a lead.';
      return;
    }
    submitting = true;
    try {
      await addCrew(input, Number(lead));
      name = '';
      lead = '';
    } catch {
      formError = 'Could not add the crew.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="crews">
  <h2>Crews</h2>
  <form data-testid="crew-form" onsubmit={submit} oninput={() => (formError = '')} onchange={() => (formError = '')}>
    <label>Name <input data-testid="crew-form-name" bind:value={name} /></label>
    <label
      >Lead
      <select data-testid="crew-form-lead" bind:value={lead}>
        <option value="">Choose a lead…</option>
        {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit">Add crew</button>
    {#if formError}<p data-testid="crew-form-error" role="alert">{formError}</p>{/if}
  </form>
  <ul data-testid="crews-list">
    {#each crews.list as crew (crew.name)}
      <CrewRow {crew} />
    {/each}
  </ul>
</section>
