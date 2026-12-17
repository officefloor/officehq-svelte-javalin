<script lang="ts">
  import { fig } from '../locale.svelte';
  import { addCrewMember, crewDueCents, personName, shownPersonName, type Crew } from '../crews.svelte';
  import { people, money } from '../people.svelte';
  import { session } from '../session.svelte';

  let { sheet, crew }: { sheet: string; crew: Crew } = $props();

  let chosen = $state('');
  let error = $state('');
  let saving = $state(false);

  const due = $derived(money(crewDueCents(crew, session.today)));

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addCrewMember(sheet, crew, chosen === '' ? null : Number(chosen));
      chosen = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<li data-testid="crew-row-{crew.name}">
  <strong data-testid="crew-name">{crew.name}</strong>
  Lead <span data-testid="crew-lead">{shownPersonName(crew.leadId, crew.lead)}</span>
  Due <span data-testid="crew-due-total">{fig(due)}</span>
  <ul>
    {#each crew.members as m (m.personId)}
      <li data-testid="crew-member-line">
        <span data-testid="crew-member-name">{personName(m.personId, m.name)}</span>
      </li>
    {/each}
  </ul>
  <form onsubmit={submit}>
    <label>
      Member
      <select data-testid="crew-member-select" bind:value={chosen} onchange={() => (error = '')}>
        <option value="">Choose…</option>
        {#each people.list as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-member-add" disabled={saving}>Add member</button>
    {#if error}<p role="alert" data-testid="crew-error">{error}</p>{/if}
  </form>
</li>
