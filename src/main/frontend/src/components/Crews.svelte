<script lang="ts">
  import { fig } from '../state/locale.svelte';
  import { session, viewDay } from '../state/session.svelte';
  import { HttpError } from '../api/http';
  import { addCrew, addCrewMember, crewDueCents, getCrews, type Crew } from '../api/crews';
  import { money } from '../api/claims';
  import { nameWithGrade, type Person } from '../api/people';

  let { people, personDue, crews = $bindable([]) }: {
    people: Person[];
    personDue: (p: Person) => number | null;
    /** The sheet's crews as last read; bindable so the header can total the crews a person leads. */
    crews?: Crew[];
  } = $props();

  const sheet = session.sheet;

  let name = $state('');
  let lead = $state('');
  let formError = $state('');
  let saving = $state(false);
  /** Per crew id: the person chosen to add. */
  let chosen = $state<Record<number, string>>({});
  /** The error shown on one crew's row. */
  let rowError = $state<{ id: number; message: string } | null>(null);

  // Re-read whenever someone joins or leaves the list (a merge moves crew memberships).
  $effect(() => {
    void people.length;
    getCrews(sheet).then((c) => (crews = c)).catch(() => (formError = 'Could not load the crews.'));
  });

  function message(e: unknown, fallback: string): string {
    if (e instanceof HttpError && e.body && typeof e.body === 'object' && 'title' in e.body) {
      return String((e.body as { title: unknown }).title);
    }
    return fallback;
  }

  function nameOf(id: number | null, fallback: string | null): string {
    if (id === null) return '';
    return people.find((p) => p.id === id)?.name ?? fallback ?? '';
  }

  /** The crew lead as the screen shows a name: with their grade in force on the sheet's today. */
  function leadName(id: number | null, fallback: string | null): string {
    const p = id === null ? undefined : people.find((x) => x.id === id);
    return p ? nameWithGrade(p, viewDay()) : nameOf(id, fallback);
  }

  function due(id: number): number | null {
    const p = people.find((x) => x.id === id);
    return p ? personDue(p) : null;
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    formError = '';
    const wanted = name.trim();
    const leadId = Number(lead);
    if (!wanted) {
      formError = 'Type a name.';
      return;
    }
    if (!leadId) {
      formError = 'Choose a lead.';
      return;
    }
    if (crews.some((c) => c.name === wanted)) {
      formError = `${wanted} is already a crew.`;
      return;
    }
    saving = true;
    try {
      crews = await addCrew(sheet, wanted, leadId);
      name = '';
    } catch (e) {
      formError = message(e, `Could not add ${wanted}.`);
    } finally {
      saving = false;
    }
  }

  async function addMember(crew: Crew): Promise<void> {
    rowError = null;
    const personId = Number(chosen[crew.id] ?? '');
    if (!personId) {
      rowError = { id: crew.id, message: 'Choose a person.' };
      return;
    }
    if (personId === crew.leadId) {
      rowError = { id: crew.id, message: 'That person leads the crew.' };
      return;
    }
    if (crew.members.some((m) => m.personId === personId)) {
      rowError = { id: crew.id, message: 'That person is already in the crew.' };
      return;
    }
    try {
      crews = await addCrewMember(sheet, crew.id, personId);
    } catch (e) {
      rowError = { id: crew.id, message: message(e, 'Could not add the member.') };
    }
  }

  function clearRowError(id: number): void {
    if (rowError?.id === id) rowError = null;
  }
</script>

<section data-testid="crews">
  <h3>Crews</h3>
  <ul data-testid="crew-list">
    {#each crews as crew (crew.id)}
      <li data-testid={`crew-row-${crew.name}`}>
        <strong data-testid="crew-name">{crew.name}</strong>
        <span>lead <span data-testid="crew-lead">{leadName(crew.leadId, crew.lead)}</span></span>
        <span>due <span data-testid="crew-due-total">{fig(money(crewDueCents(crew, due)))}</span></span>
        <ul>
          {#each crew.members as m (m.personId)}
            <li data-testid="crew-member-line">{nameOf(m.personId, m.name)}</li>
          {/each}
        </ul>
        <label>
          Member
          <select data-testid="crew-member-select" bind:value={chosen[crew.id]} onchange={() => clearRowError(crew.id)}>
            <option value="">—</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
          </select>
        </label>
        <button type="button" data-testid="crew-member-add" onclick={() => addMember(crew)}>Add member</button>
        {#if rowError?.id === crew.id}<p data-testid="crew-error" role="alert">{rowError.message}</p>{/if}
      </li>
    {/each}
  </ul>
  <form data-testid="crew-form" onsubmit={submit} oninput={() => (formError = '')} onchange={() => (formError = '')}>
    <label>
      Crew name
      <input data-testid="crew-form-name" bind:value={name} />
    </label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={lead}>
        <option value="">—</option>
        {#each people as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit" disabled={saving}>Add crew</button>
    {#if formError}<p data-testid="crew-form-error" role="alert">{formError}</p>{/if}
  </form>
</section>
