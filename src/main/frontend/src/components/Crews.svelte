<script lang="ts">
  import { figure } from '../locale.svelte';
  import { crews, addCrew, addCrewMember, crewDueCents, type Crew } from '../crews.svelte';
  import { people } from '../people.svelte';
  import { money } from '../claims.svelte';
  import { pools } from '../pools.svelte';
  import { shownName } from '../rates.svelte';

  /** The crew's lead as the screen shows a name (with their grade in force today); the plain name when not listed. */
  function leadName(crew: Crew): string {
    const p = people.list.find((x) => x.id === crew.leadId);
    return p ? shownName(p) : (crew.lead ?? '');
  }

  let name = $state('');
  let lead = $state('');
  let formError = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  // The member choice of each crew's row, and the error shown on it.
  let chosen = $state<Record<string, string>>({});
  let rowError = $state<{ crew: string; message: string } | null>(null);
  let adding = false;

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const n = name.trim();
    const leadId = Number(lead);
    if (n === '') {
      formError = 'Type a crew name.';
      return;
    }
    if (!leadId) {
      formError = 'Choose a lead.';
      return;
    }
    if (crews.list.some((k) => k.name === n)) {
      formError = 'A crew of that name is already on the sheet.';
      return;
    }
    if (pools.list.some((p) => p.name === n)) {
      formError = 'A pool of that name is already on the sheet.';
      return;
    }
    submitting = true;
    try {
      await addCrew(n, leadId);
      name = '';
    } catch {
      formError = 'The crew could not be added.';
    } finally {
      submitting = false;
    }
  }

  async function addMember(event: SubmitEvent, crew: Crew): Promise<void> {
    event.preventDefault();
    if (adding) return;
    rowError = null;
    const personId = Number(chosen[crew.name] ?? '');
    if (!personId) {
      rowError = { crew: crew.name, message: 'Choose a person.' };
      return;
    }
    if (crew.leadId === personId) {
      rowError = { crew: crew.name, message: 'The lead cannot be a member of their own crew.' };
      return;
    }
    if (crew.members.some((m) => m.personId === personId)) {
      rowError = { crew: crew.name, message: 'That person is already in the crew.' };
      return;
    }
    adding = true;
    try {
      await addCrewMember(crew.name, personId);
    } catch {
      rowError = { crew: crew.name, message: 'The member could not be added.' };
    } finally {
      adding = false;
    }
  }

  function clearRow(crew: string): void {
    if (rowError?.crew === crew) rowError = null;
  }
</script>

<section data-testid="crews">
  <h2>Crews</h2>
  <form data-testid="crew-form" onsubmit={submit}>
    <label>Name <input data-testid="crew-form-name" bind:value={name} oninput={() => (formError = '')} /></label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={lead} onchange={() => (formError = '')}>
        <option value="">—</option>
        {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit">Add crew</button>
    {#if formError}<p data-testid="crew-form-error" role="alert">{formError}</p>{/if}
  </form>
  <ul data-testid="crews-list">
    {#each crews.list as crew (crew.name)}
      <li data-testid="crew-row-{crew.name}">
        <strong data-testid="crew-name">{crew.name}</strong>
        Lead <span data-testid="crew-lead">{leadName(crew)}</span>
        Due-total <span data-testid="crew-due-total">{figure(money(crewDueCents(crew)))}</span>
        <ul>
          {#each crew.members as m (m.personId)}
            <li data-testid="crew-member-line">{people.list.find((p) => p.id === m.personId)?.name ?? m.name}</li>
          {/each}
        </ul>
        <form onsubmit={(e) => addMember(e, crew)}>
          <label>
            Member
            <select data-testid="crew-member-select" bind:value={chosen[crew.name]} onchange={() => clearRow(crew.name)}>
              <option value="">—</option>
              {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
            </select>
          </label>
          <button type="submit" data-testid="crew-member-add">Add member</button>
          {#if rowError?.crew === crew.name}<p data-testid="crew-error" role="alert">{rowError.message}</p>{/if}
        </form>
      </li>
    {/each}
  </ul>
</section>
