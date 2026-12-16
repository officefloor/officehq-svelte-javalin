<script lang="ts">
  import { session } from '../session.svelte';
  import { people, type Crew } from '../people.svelte';
  import { postJson } from '../api/http';
  import CrewRow from './CrewRow.svelte';

  let name = $state('');
  /** The chosen lead: a person's id, or '' for none. */
  let lead = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const n = name.trim();
    if (n === '') {
      formError = 'Type a name for the crew.';
      return;
    }
    if (lead === '') {
      formError = 'Choose a lead for the crew.';
      return;
    }
    if (people.crews.some((c) => c.name === n)) {
      formError = 'The sheet already has a crew of that name.';
      return;
    }
    if (people.pools.some((p) => p.name === n)) {
      formError = 'The sheet has a pool of that name, and a crew is a pool.';
      return;
    }
    saving = true;
    try {
      people.crews = await postJson<Crew[]>(`/api/sheets/${encodeURIComponent(session.sheet)}/crews`, {
        name: n,
        leadId: Number(lead),
      });
      name = '';
      lead = '';
    } catch {
      formError = 'The crew could not be added: its name may already be taken.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="crews">
  <h2>Crews</h2>
  <table data-testid="crews-list">
    <thead>
      <tr><th>Crew</th><th>Lead</th><th>Members</th><th>Due-total</th><th>Add member</th></tr>
    </thead>
    <tbody>
      {#each people.crews as crew (crew.name)}
        <CrewRow {crew} />
      {/each}
    </tbody>
  </table>
  <form data-testid="crew-form" onsubmit={submit}>
    <label>
      Crew name
      <input data-testid="crew-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={lead} onchange={() => (formError = '')}>
        <option value="">Choose a lead</option>
        {#each people.list as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit" disabled={saving}>Add crew</button>
    {#if formError}<p data-testid="crew-form-error">{formError}</p>{/if}
  </form>
</section>
