<script lang="ts">
  import { onMount } from 'svelte';
  import { HttpError } from '../api/http';
  import { addCrew, listCrews, type Crew } from '../api/crews';
  import type { Person } from '../api/people';
  import CrewRow from './CrewRow.svelte';

  // The sheet's crews: the form that adds one (a name and a lead chosen from the people), and a
  // row for each with its lead, its members and its due-total, worked out by `dueTotal`.
  // The crews, as loaded here, are bound back to the parent.
  let {
    sheetId,
    people,
    dueTotal,
    crews = $bindable([]),
    onchanged = () => {},
  }: {
    sheetId: string;
    people: Person[];
    dueTotal: (crew: Crew) => string;
    crews?: Crew[];
    /** Called after a crew is added or changed: a crew is also a pool. */
    onchanged?: () => void;
  } = $props();

  let listError = $state('');
  let name = $state('');
  let lead = $state('');
  let error = $state('');
  let saving = $state(false);

  onMount(async () => {
    try {
      crews = await listCrews(sheetId);
    } catch {
      listError = 'Could not load the crews on this sheet.';
    }
  });

  function replace(crew: Crew): void {
    const i = crews.findIndex((c) => c.id === crew.id);
    if (i >= 0) crews[i] = crew;
    else crews.push(crew);
    onchanged();
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const n = name.trim();
    if (n === '') {
      error = 'Type a name for the crew.';
      return;
    }
    if (crews.some((c) => c.name.toLowerCase() === n.toLowerCase())) {
      error = `There is already a crew named ${n}.`;
      return;
    }
    const leadId = Number(lead);
    if (lead === '' || !people.some((p) => p.id === leadId)) {
      error = 'Choose the lead of the crew.';
      return;
    }
    saving = true;
    try {
      replace(await addCrew(sheetId, n, leadId));
      name = '';
      lead = '';
    } catch (e) {
      const title = e instanceof HttpError ? (e.body as { title?: unknown } | undefined)?.title : undefined;
      error = e instanceof HttpError && e.status === 409
        ? (typeof title === 'string' ? `${title}.` : `There is already a crew named ${n}.`)
        : `Could not add crew ${n}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="crews">
  <h3>Crews</h3>
  <form onsubmit={submit}>
    <label>
      Name
      <input data-testid="crew-form-name" bind:value={name} oninput={() => (error = '')} />
    </label>
    <label>
      Lead
      <select data-testid="crew-form-lead" bind:value={lead} onchange={() => (error = '')}>
        <option value="">Choose…</option>
        {#each people as p (p.id)}
          <option value={String(p.id)}>{p.name}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="crew-form-submit" disabled={saving}>Add crew</button>
    {#if error}
      <p role="alert" data-testid="crew-form-error">{error}</p>
    {/if}
  </form>
  {#if listError}
    <p role="alert">{listError}</p>
  {/if}
  <ul data-testid="crew-list">
    {#each crews as crew (crew.id)}
      <CrewRow {sheetId} {crew} {people} dueTotal={dueTotal(crew)} onchanged={replace} />
    {/each}
  </ul>
</section>
