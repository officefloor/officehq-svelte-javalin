<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { addCrewMember, type Crew } from '../api/crews';
  import { nameWithGrade, type Person } from '../api/people';
  import { session } from '../session.svelte';

  // One crew: its lead, its due-total (the lead's and the members' due-totals added up, n/a
  // skipped), its members, and the entry that adds a member (never the lead or one already in it).
  let {
    sheetId,
    crew,
    people,
    dueTotal,
    onchanged,
  }: { sheetId: string; crew: Crew; people: Person[]; dueTotal: string; onchanged: (crew: Crew) => void } = $props();

  // The lead as the screen shows a name: with the grade in force on the sheet's today.
  const leadShown = $derived.by(() => {
    const lead = people.find((p) => p.id === crew.leadId);
    return lead ? nameWithGrade(lead, session.today) : crew.lead;
  });

  let choice = $state('');
  let error = $state('');
  let saving = $state(false);

  async function add(): Promise<void> {
    if (saving) return;
    error = '';
    const id = Number(choice);
    if (choice === '' || !people.some((p) => p.id === id)) {
      error = 'Choose a person to add to the crew.';
      return;
    }
    if (id === crew.leadId) {
      error = 'The lead is already in this crew.';
      return;
    }
    if (crew.members.some((m) => m.personId === id)) {
      error = 'That person is already in this crew.';
      return;
    }
    saving = true;
    try {
      onchanged(await addCrewMember(sheetId, crew.id, id));
      choice = '';
    } catch (e) {
      error = e instanceof HttpError && e.status === 409
        ? 'That person is already in this crew.'
        : 'Could not add the member to the crew.';
    } finally {
      saving = false;
    }
  }
</script>

<li data-testid="crew-row-{crew.name}">
  <strong data-testid="crew-name">{crew.name}</strong>
  Lead <span data-testid="crew-lead">{leadShown}</span>
  Due total <span data-testid="crew-due-total">{fig(dueTotal)}</span>
  <ul>
    {#each crew.members as m (m.personId)}
      <li data-testid="crew-member-line">{m.name}</li>
    {/each}
  </ul>
  <label>
    Member
    <select data-testid="crew-member-select" bind:value={choice} onchange={() => (error = '')}>
      <option value="">Choose…</option>
      {#each people as p (p.id)}
        <option value={String(p.id)}>{p.name}</option>
      {/each}
    </select>
  </label>
  <button type="button" data-testid="crew-member-add" disabled={saving} onclick={add}>Add member</button>
  {#if error}
    <p role="alert" data-testid="crew-error">{error}</p>
  {/if}
</li>
