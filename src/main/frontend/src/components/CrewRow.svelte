<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { crewDueCents, money, people, shownName, type Crew } from '../people.svelte';
  import { postJson } from '../api/http';

  let { crew }: { crew: Crew } = $props();

  /** The chosen member: a person's id, or '' for none. */
  let member = $state('');
  let error = $state('');
  let saving = $state(false);

  const dueTotal = $derived(money(crewDueCents(crew)));
  /** The lead as the screen shows a name (with their grade in force today); the stored name if not found. */
  const lead = $derived.by(() => {
    const p = crew.leadId === null ? undefined : people.list.find((x) => x.id === crew.leadId);
    return p === undefined ? crew.lead : shownName(p);
  });

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second press before the first has answered
    error = '';
    if (member === '') {
      error = 'Choose a person to add.';
      return;
    }
    const id = Number(member);
    if (id === crew.leadId) {
      error = 'The lead is in the crew already.';
      return;
    }
    if (crew.members.some((m) => m.personId === id)) {
      error = 'That person is in the crew already.';
      return;
    }
    saving = true;
    try {
      people.crews = await postJson<Crew[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/crews/${encodeURIComponent(crew.name)}/members`,
        { personId: id },
      );
      member = '';
    } catch {
      error = 'The member could not be added: they may lead the crew or be in it already.';
    } finally {
      saving = false;
    }
  }
</script>

<tr data-testid="crew-row-{crew.name}">
  <td data-testid="crew-name">{crew.name}</td>
  <td data-testid="crew-lead">{lead}</td>
  <td>
    <ul>
      {#each crew.members as m (m.personId)}
        <li data-testid="crew-member-line">{m.name}</li>
      {/each}
    </ul>
  </td>
  <td data-testid="crew-due-total">{fig(dueTotal)}</td>
  <td>
    <form onsubmit={add}>
      <select data-testid="crew-member-select" bind:value={member} onchange={() => (error = '')}>
        <option value="">Choose a person</option>
        {#each people.list as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
      <button type="submit" data-testid="crew-member-add" disabled={saving}>Add member</button>
      {#if error}<p data-testid="crew-error">{error}</p>{/if}
    </form>
  </td>
</tr>
