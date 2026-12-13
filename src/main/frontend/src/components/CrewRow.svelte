<script lang="ts">
  import { fig } from '../locale.svelte';
  import { HttpError } from '../api/http';
  import { people, displayName } from '../people.svelte';
  import { addCrewMember, crewDueTotal, type Crew } from '../crews.svelte';

  let { crew }: { crew: Crew } = $props();

  let member = $state('');
  let error = $state('');
  let submitting = false;

  const dueTotal = $derived(crewDueTotal(crew));
  // The lead as the screen shows a name: with their grade in force on the sheet's today.
  const leadPerson = $derived(people.list.find((p) => p.id === crew.leadId));
  const leadShown = $derived(leadPerson ? displayName(leadPerson) : crew.lead);

  async function add(): Promise<void> {
    if (submitting) return;
    error = '';
    if (!member) {
      error = 'Choose a member.';
      return;
    }
    const personId = Number(member);
    if (personId === crew.leadId) {
      error = 'The lead cannot also be a member of the crew.';
      return;
    }
    if (crew.members.some((m) => m.personId === personId)) {
      error = 'That person is already in the crew.';
      return;
    }
    submitting = true;
    try {
      await addCrewMember(crew.name, personId);
      member = '';
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | null)?.title : undefined;
      error = typeof title === 'string' && title ? `${title}.` : 'Could not add the member.';
    } finally {
      submitting = false;
    }
  }
</script>

<li data-testid="crew-row-{crew.name}">
  <span data-testid="crew-name">{crew.name}</span>
  Lead <span data-testid="crew-lead">{leadShown}</span>
  Due <span data-testid="crew-due-total">{fig(dueTotal)}</span>
  <ul>
    {#each crew.members as m (m.personId)}
      <li data-testid="crew-member-line"><span data-testid="crew-member-name">{m.name}</span></li>
    {/each}
  </ul>
  <div oninput={() => (error = '')} onchange={() => (error = '')}>
    <select data-testid="crew-member-select" aria-label="Member" bind:value={member}>
      <option value="">Choose a member…</option>
      {#each people.list as p (p.id)}<option value={String(p.id)}>{p.name}</option>{/each}
    </select>
    <button type="button" data-testid="crew-member-add" onclick={add}>Add member</button>
  </div>
  {#if error}<p data-testid="crew-error" role="alert">{error}</p>{/if}
</li>
