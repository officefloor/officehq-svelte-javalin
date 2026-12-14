<script lang="ts">
  import { getJson, postJson } from '../api/http';
  import { formatCents, figure } from '../money';

  type Member = { personId: number; name: string };
  /** leadId is null once the lead has left the sheet (lead is then ''). */
  type Crew = { name: string; leadId: number | null; lead: string; members: Member[] };

  let {
    sheet,
    people,
    dueOf,
    nameOf,
    reload = 0,
    ondues,
    onpeople,
    onchange,
  }: {
    sheet: string;
    /** The sheet's people: the ones a lead and a member are chosen from. */
    people: { id: number; name: string }[];
    /** A person's due-total in cents by id (null: n/a, or not on the sheet). */
    dueOf: (personId: number) => number | null;
    /** A person's name as the screen shows it, with their grade in force today (null: not on the sheet). */
    nameOf: (personId: number) => string | null;
    /** Goes up when the crews must be read again (a merge or transfer changed them). */
    reload?: number;
    /** Told each crew's lead id and due-total in cents whenever the crews or their figures change. */
    ondues?: (dues: { leadId: number; due: number }[]) => void;
    /** Told each crew's people (its lead's and members' ids) whenever the crews change. */
    onpeople?: (crews: number[][]) => void;
    /** Told when a crew or a crew member was added: each crew is also a pool. */
    onchange?: () => void;
  } = $props();

  let crews = $state<Crew[]>([]);
  let name = $state('');
  let lead = $state('');
  let error = $state('');
  let saving = $state(false);
  /** Per crew: the chosen person's id and the crew's error. */
  let chosen = $state<Record<string, string>>({});
  let errors = $state<Record<string, string>>({});

  const url = $derived(`/api/sheets/${encodeURIComponent(sheet)}/crews`);

  $effect(() => {
    const at = url;
    void reload;
    getJson<Crew[]>(at)
      .then((loaded) => {
        if (at === url) crews = loaded;
      })
      .catch(() => (error = 'The crews could not be loaded.'));
  });

  /** A crew's due-total in cents: its lead's and members' due-totals added up, n/a skipped. */
  function crewDue(crew: Crew): number {
    return [...(crew.leadId === null ? [] : [crew.leadId]), ...crew.members.map((m) => m.personId)].reduce(
      (sum, id) => sum + (dueOf(id) ?? 0),
      0,
    );
  }

  $effect(() => {
    onpeople?.(crews.map((crew) => [...(crew.leadId === null ? [] : [crew.leadId]), ...crew.members.map((m) => m.personId)]));
  });

  $effect(() => {
    ondues?.(
      crews.flatMap((crew) => (crew.leadId === null ? [] : [{ leadId: crew.leadId, due: crewDue(crew) }])),
    );
  });

  async function add(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const trimmed = name.trim();
    if (trimmed === '') {
      error = 'Type a crew name.';
      return;
    }
    if (crews.some((c) => c.name === trimmed)) {
      error = 'A crew with that name already exists.';
      return;
    }
    if (lead === '') {
      error = 'Choose the crew’s lead.';
      return;
    }
    saving = true;
    try {
      crews = await postJson<Crew[]>(url, { name: trimmed, leadId: Number(lead) });
      onchange?.();
    } catch {
      error = 'The crew could not be added: its name must not be blank or already used by a crew or a pool.';
    } finally {
      saving = false;
    }
  }

  async function addMember(crew: Crew): Promise<void> {
    errors[crew.name] = '';
    const personId = Number(chosen[crew.name] ?? '');
    if (!personId) {
      errors[crew.name] = 'Choose a person.';
      return;
    }
    if (crew.leadId === personId) {
      errors[crew.name] = 'That person is the crew’s lead.';
      return;
    }
    if (crew.members.some((m) => m.personId === personId)) {
      errors[crew.name] = 'That person is already in the crew.';
      return;
    }
    try {
      crews = await postJson<Crew[]>(`${url}/${encodeURIComponent(crew.name)}/members`, { personId });
      onchange?.();
    } catch {
      errors[crew.name] = 'The member could not be added: the lead, or a person already in the crew, cannot be.';
    }
  }
</script>

<section data-testid="crews">
  <h4>Crews</h4>
  <form data-testid="crew-form" onsubmit={add} oninput={() => (error = '')} onchange={() => (error = '')}>
    <label>Name <input data-testid="crew-form-name" bind:value={name} /></label>
    <label
      >Lead
      <select data-testid="crew-form-lead" bind:value={lead}>
        <option value="">Choose the lead</option>
        {#each people as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit" disabled={saving}>Add crew</button>
    {#if error}<p data-testid="crew-form-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="crew-list">
    {#each crews as crew (crew.name)}
      <li data-testid={`crew-row-${crew.name}`}>
        <strong data-testid="crew-name">{crew.name}</strong>
        <span>Lead <strong data-testid="crew-lead">{crew.leadId === null ? crew.lead : (nameOf(crew.leadId) ?? crew.lead)}</strong></span>
        <span>Due <strong data-testid="crew-due-total">{figure(formatCents(crewDue(crew)))}</strong></span>
        <ul>
          {#each crew.members as m (m.personId)}
            <li data-testid="crew-member-line">{m.name}</li>
          {/each}
        </ul>
        <form
          onsubmit={(e) => {
            e.preventDefault();
            addMember(crew);
          }}
          onchange={() => (errors[crew.name] = '')}
        >
          <select data-testid="crew-member-select" bind:value={chosen[crew.name]}>
            <option value="">Choose a person</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
          </select>
          <button type="submit" data-testid="crew-member-add">Add member</button>
          {#if errors[crew.name]}<p data-testid="crew-error" role="alert">{errors[crew.name]}</p>{/if}
        </form>
      </li>
    {/each}
  </ul>
</section>
