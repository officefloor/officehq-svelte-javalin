<script lang="ts">
  import { fig } from '../locale.svelte';
  import { crews, addCrew, addCrewMember, crewDueCents, nameOf, type Crew } from '../crews.svelte';
  import { people } from '../people.svelte';
  import { dueText } from '../rates.svelte';
  import { pools } from '../pools.svelte';
  import { shownName } from '../figures.svelte';

  let { sheet }: { sheet: string } = $props();

  /** The crew lead as the screen shows a name: with their grade in force today. */
  function leadName(crew: Crew): string {
    const p = people.list.find((x) => x.id === crew.leadId);
    return p ? shownName(p) : crew.lead;
  }

  let name = $state('');
  let lead = $state('');
  let error = $state('');
  let saving = $state(false);

  // Per crew: the member form's chosen person (an id) and its error.
  let chosen = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});
  let adding = $state<Record<string, boolean>>({});

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const n = name.trim();
    if (n === '') {
      error = 'Type the crew name.';
      return;
    }
    const leadId = Number(lead);
    if (!leadId) {
      error = 'Choose the crew lead.';
      return;
    }
    if (crews.list.some((w) => w.name === n)) {
      error = 'There is already a crew with that name.';
      return;
    }
    if (pools.list.some((p) => p.name === n)) {
      error = 'There is already a pool with that name.';
      return;
    }
    saving = true;
    try {
      await addCrew(sheet, n, leadId);
      name = '';
    } catch {
      error = 'Could not add that crew: the name may already be used.';
    } finally {
      saving = false;
    }
  }

  async function addMember(event: SubmitEvent, crew: Crew): Promise<void> {
    event.preventDefault();
    if (adding[crew.name]) return;
    errors[crew.name] = '';
    const personId = Number(chosen[crew.name] ?? '');
    if (!personId) {
      errors[crew.name] = 'Choose a person.';
      return;
    }
    if (personId === crew.leadId) {
      errors[crew.name] = 'The lead is already in the crew.';
      return;
    }
    if (crew.members.some((m) => m.personId === personId)) {
      errors[crew.name] = 'That person is already in the crew.';
      return;
    }
    adding[crew.name] = true;
    try {
      await addCrewMember(sheet, crew.name, personId);
    } catch {
      errors[crew.name] = 'Could not add that member.';
    } finally {
      adding[crew.name] = false;
    }
  }
</script>

<section data-testid="crews">
  <h3>Crews</h3>
  <ul data-testid="crews-list">
    {#each crews.list as crew (crew.name)}
      <li data-testid="crew-row-{crew.name}">
        <strong data-testid="crew-name">{crew.name}</strong>
        Lead <span data-testid="crew-lead">{leadName(crew)}</span>
        Due-total <span data-testid="crew-due-total">{fig(dueText(crewDueCents(crew)))}</span>
        <ul>
          {#each crew.members as m (m.personId)}
            <li data-testid="crew-member-line">{nameOf(m.personId, m.name)}</li>
          {/each}
        </ul>
        <form onsubmit={(e) => addMember(e, crew)}>
          <select
            data-testid="crew-member-select"
            bind:value={chosen[crew.name]}
            onchange={() => (errors[crew.name] = '')}
          >
            <option value="">Choose a person</option>
            {#each people.list as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
          </select>
          <button type="submit" data-testid="crew-member-add" disabled={adding[crew.name]}>Add member</button>
          {#if errors[crew.name]}<p data-testid="crew-error" role="alert">{errors[crew.name]}</p>{/if}
        </form>
      </li>
    {/each}
  </ul>
  <form data-testid="crew-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="crew-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={lead} onchange={() => (error = '')}>
        <option value="">Choose a person</option>
        {#each people.list as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit" disabled={saving}>Add crew</button>
    {#if error}<p data-testid="crew-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
