<script lang="ts">
  import { figure } from '../state/locale.svelte';
  import { crews, addCrew, addCrewMember, type Crew, type CrewPerson } from '../state/crews.svelte';
  import { people } from '../state/people.svelte';
  import { pools } from '../state/pools.svelte';
  import { nameWithGrade } from '../state/grades';
  import { crewDueTotal } from '../state/rates.svelte';

  let name = $state('');
  let lead = $state('');
  let formError = $state('');
  let busy = false;

  // Per crew: the chosen person (an id) and the crew's error.
  let chosen = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});
  const memberBusy = new Set<string>();

  function nameOf(m: CrewPerson): string {
    return people.list.find((p) => p.id === m.personId)?.name ?? m.name;
  }

  /** The crew's lead as the screen shows a person: with their grade in force today. */
  function leadOf(m: CrewPerson): string {
    const person = people.list.find((p) => p.id === m.personId);
    return person ? nameWithGrade(person) : m.name;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    formError = '';
    const n = name.trim();
    if (!n) {
      formError = 'Type the crew name.';
      return;
    }
    if (!lead) {
      formError = 'Choose the crew lead.';
      return;
    }
    if (crews.list.some((c) => c.name === n)) {
      formError = 'That crew is already on the sheet.';
      return;
    }
    if (pools.list.some((p) => p.name === n)) {
      formError = 'A pool of the sheet has that name.';
      return;
    }
    busy = true;
    try {
      await addCrew(n, Number(lead));
      name = '';
    } catch {
      formError = 'Could not add the crew: it is blank, already on the sheet, a pool\'s name, or the lead is not on it.';
    } finally {
      busy = false;
    }
  }

  async function addMember(crew: Crew): Promise<void> {
    if (memberBusy.has(crew.name)) return;
    errors[crew.name] = '';
    const member = chosen[crew.name] ?? '';
    if (!member) {
      errors[crew.name] = 'Choose a person.';
      return;
    }
    const id = Number(member);
    if (crew.lead.personId === id) {
      errors[crew.name] = 'The lead is already in the crew.';
      return;
    }
    if (crew.members.some((m) => m.personId === id)) {
      errors[crew.name] = 'That person is already in the crew.';
      return;
    }
    memberBusy.add(crew.name);
    try {
      await addCrewMember(crew.name, id);
    } catch {
      errors[crew.name] = 'Could not add the member: they lead the crew or are already in it.';
    } finally {
      memberBusy.delete(crew.name);
    }
  }
</script>

<section data-testid="crews">
  <h2>Crews</h2>

  <form data-testid="crew-form" onsubmit={submit}>
    <label>
      Name
      <input type="text" data-testid="crew-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={lead} onchange={() => (formError = '')}>
        <option value="">—</option>
        {#each people.list as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit">Add crew</button>
    {#if formError}<p data-testid="crew-form-error" role="alert">{formError}</p>{/if}
  </form>

  <ul data-testid="crew-list">
    {#each crews.list as crew (crew.name)}
      <li data-testid="crew-row-{crew.name}">
        <strong>{crew.name}</strong>
        — lead <span data-testid="crew-lead">{leadOf(crew.lead)}</span>,
        due-total <span data-testid="crew-due-total">{figure(crewDueTotal(crew))}</span>
        <ul>
          {#each crew.members as m (m.personId)}
            <li data-testid="crew-member-line">{nameOf(m)}</li>
          {/each}
        </ul>
        <label>
          Member
          <select
            data-testid="crew-member-select"
            bind:value={chosen[crew.name]}
            onchange={() => (errors[crew.name] = '')}
          >
            <option value="">—</option>
            {#each people.list as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
          </select>
        </label>
        <button type="button" data-testid="crew-member-add" onclick={() => addMember(crew)}>Add member</button>
        {#if errors[crew.name]}<p data-testid="crew-error" role="alert">{errors[crew.name]}</p>{/if}
      </li>
    {/each}
  </ul>
</section>
