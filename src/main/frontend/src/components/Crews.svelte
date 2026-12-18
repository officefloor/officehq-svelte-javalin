<script lang="ts" module>
  export type CrewMember = { personId: number; name: string };
  export type Crew = { id: number; name: string; leadId: number | null; lead: string | null; members: CrewMember[] };

  // A crew's due-total: its lead's and members' due-totals added up, n/a skipped.
  export function crewDueTotal(crew: Crew, dueByPerson: Map<number, number | null>): number {
    let sum = 0;
    for (const id of [...(crew.leadId === null ? [] : [crew.leadId]), ...crew.members.map((m) => m.personId)]) sum += dueByPerson.get(id) ?? 0;
    return sum;
  }
</script>

<script lang="ts">
  import { showCents } from '../locale.svelte';
  import { getJson, postJson, HttpError } from '../api/http';

  type MemberForm = { person: string; error: string; saving: boolean };

  // The sheet's crews. `loaded` changes on every sheet load, so the list is re-read then. `people` is
  // every person on the sheet: the ones a lead or a member is chosen from, and whose names are shown;
  // `shownNames` is each person's name as the screen shows it (with their grade), used for the lead.
  // `dueByPerson` is each person's due-total as the people list shows it (null for n/a); a crew's
  // due-total is its lead's and members' due-totals added up, n/a skipped. `crews` is bindable so
  // the header can add up the crews the signed-in user leads. `pools` is the sheet's pools: a crew cannot
  // take a pool's name.
  let {
    sheetId,
    loaded,
    people,
    shownNames = new Map(),
    dueByPerson,
    pools = [],
    crews = $bindable([]),
  }: {
    sheetId: string;
    loaded: number;
    people: { id: number; name: string }[];
    shownNames?: Map<number, string>;
    dueByPerson: Map<number, number | null>;
    pools?: { name: string }[];
    crews?: Crew[];
  } = $props();

  let forms = $state<Record<number, MemberForm>>({});
  let nameInput = $state('');
  let leadInput = $state('');
  let error = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/crews`);
  const names = $derived(new Map(people.map((p) => [p.id, p.name])));

  function withForms(list: Crew[]): Crew[] {
    for (const k of list) forms[k.id] ??= { person: '', error: '', saving: false };
    return list;
  }

  function dueTotal(crew: Crew): number {
    return crewDueTotal(crew, dueByPerson);
  }

  $effect(() => {
    const path = base;
    void loaded;
    let current = true;
    crews = [];
    forms = {};
    error = '';
    getJson<Crew[]>(path)
      .then((list) => {
        if (current) crews = withForms(list);
      })
      .catch(() => {
        if (current) error = 'The crews could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const name = nameInput.trim();
    if (!name) {
      error = 'Type the crew name.';
      return;
    }
    if (crews.some((k) => k.name === name)) {
      error = 'There is already a crew of that name.';
      return;
    }
    if (pools.some((p) => p.name === name)) {
      error = 'There is already a pool of that name.';
      return;
    }
    const leadId = Number(leadInput);
    if (!leadInput || !Number.isInteger(leadId)) {
      error = 'Choose the crew lead.';
      return;
    }
    const path = base;
    saving = true;
    try {
      const added = await postJson<Crew>(path, { name, leadId });
      if (path === base) {
        crews = withForms([...crews, added]);
        nameInput = '';
        leadInput = '';
      }
    } catch (e) {
      if (path === base) {
        error =
          e instanceof HttpError && e.status === 409
            ? 'There is already a crew or a pool of that name.'
            : e instanceof HttpError && e.status === 400
              ? 'Type the crew name and choose its lead.'
              : 'The crew could not be added.';
      }
    } finally {
      saving = false;
    }
  }

  async function addMember(crew: Crew): Promise<void> {
    const form = forms[crew.id];
    if (form.saving) return;
    form.error = '';
    const personId = Number(form.person);
    if (!form.person || !Number.isInteger(personId)) {
      form.error = 'Choose a person.';
      return;
    }
    if (personId === crew.leadId) {
      form.error = 'That person leads the crew.';
      return;
    }
    if (crew.members.some((m) => m.personId === personId)) {
      form.error = 'That person is already in the crew.';
      return;
    }
    const path = base;
    form.saving = true;
    try {
      const added = await postJson<CrewMember>(`${path}/${crew.id}/members`, { personId });
      if (path === base) {
        crews = crews.map((k) => (k.id === crew.id ? { ...k, members: [...k.members, added] } : k));
        form.person = '';
      }
    } catch (e) {
      if (path === base) {
        form.error =
          e instanceof HttpError && e.status === 409
            ? 'That person leads the crew or is already in it.'
            : 'The member could not be added.';
      }
    } finally {
      form.saving = false;
    }
  }
</script>

<section data-testid="crews">
  <h3>Crews</h3>
  <form data-testid="crew-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="crew-form-name" bind:value={nameInput} oninput={() => (error = '')} />
    </label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={leadInput} onchange={() => (error = '')}>
        <option value="">Choose the lead</option>
        {#each people as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit" disabled={saving}>Add crew</button>
    {#if error}<p data-testid="crew-form-error">{error}</p>{/if}
  </form>
  <ul data-testid="crew-list">
    {#each crews as crew (crew.id)}
      {@const form = forms[crew.id]}
      <li data-testid="crew-row-{crew.name}">
        <strong data-testid="crew-name">{crew.name}</strong>
        Lead: <span data-testid="crew-lead">{crew.leadId === null ? '' : (shownNames.get(crew.leadId) ?? names.get(crew.leadId) ?? crew.lead)}</span>
        Due-total: <span data-testid="crew-due-total">{showCents(dueTotal(crew))}</span>
        <ul>
          {#each crew.members as m (m.personId)}
            <li data-testid="crew-member-line">{names.get(m.personId) ?? m.name}</li>
          {/each}
        </ul>
        <form
          onsubmit={(e) => {
            e.preventDefault();
            void addMember(crew);
          }}
        >
          <select data-testid="crew-member-select" bind:value={form.person} onchange={() => (form.error = '')}>
            <option value="">Choose a person</option>
            {#each people as p (p.id)}
              <option value={String(p.id)}>{p.name}</option>
            {/each}
          </select>
          <button type="submit" data-testid="crew-member-add" disabled={form.saving}>Add member</button>
          {#if form.error}<p data-testid="crew-error">{form.error}</p>{/if}
        </form>
      </li>
    {/each}
  </ul>
</section>
