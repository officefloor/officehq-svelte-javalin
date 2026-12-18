<script lang="ts">
  import { session } from '../state/session.svelte';
  import { HttpError } from '../api/http';
  import { GRADES, addPerson, listPeople, updatePerson, type Grade, type Person } from '../api/people';
  import { claimedCents, money, type Claim } from '../api/claims';
  import { dueText, listRates, personDueCents, type Rates as GradeRates } from '../api/rates';
  import Claims from './Claims.svelte';
  import Rates from './Rates.svelte';

  const sheet = session.sheet;

  let people = $state<Person[]>([]);
  let loadError = $state('');
  let rates = $state<GradeRates>([]);
  let claimedTotal = $derived(people.reduce((sum, p) => sum + claimedCents(p.claims), 0));

  /** A person's due-total in cents: the sum of their counting claims' due figures; null (n/a) when
   *  their grade has no rate on the sheet's today and no settled claim keeps a figure. */
  function personDue(p: Person): number | null {
    return personDueCents(p.claims, rates, p.grade, session.today);
  }

  // The sheet's due-total skips anyone whose grade has no rate.
  let dueTotal = $derived(people.reduce((sum, p) => sum + (personDue(p) ?? 0), 0));

  function setClaims(personId: number, claims: Claim[]): void {
    people = people.map((p) => (p.id === personId ? { ...p, claims } : p));
  }

  let editingId = $state<number | null>(null);
  let name = $state('');
  let grade = $state<Grade>('A');
  let error = $state('');
  let saving = $state(false);

  async function load(): Promise<void> {
    try {
      [people, rates] = await Promise.all([listPeople(sheet), listRates(sheet)]);
      loadError = '';
    } catch {
      loadError = 'Could not load the people on this sheet.';
    }
  }

  $effect(() => {
    load();
  });

  function startEdit(p: Person): void {
    editingId = p.id;
    name = p.name;
    grade = p.grade;
    error = '';
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    error = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    error = '';
    if (!name.trim()) {
      error = 'Type a name.';
      return;
    }
    saving = true;
    try {
      if (editingId === null) {
        const added = await addPerson(sheet, { name: name.trim(), grade });
        people = [...people, added];
      } else {
        const saved = await updatePerson(sheet, editingId, { name: name.trim(), grade });
        people = people.map((p) => (p.id === saved.id ? saved : p));
      }
      reset();
    } catch (e) {
      error = e instanceof HttpError && e.status === 409
        ? 'That name is already in use on this sheet.'
        : editingId === null ? 'Could not add this person.' : 'Could not save this person.';
    } finally {
      saving = false;
    }
  }
</script>

<Rates {rates} onchange={(r) => (rates = r)} />

<section data-testid="people">
  <h2>People</h2>
  <p>Claimed in total: <span data-testid="rollup-claimed-total">{money(claimedTotal)}</span></p>
  <p>Due in total: <span data-testid="rollup-due-total">{money(dueTotal)}</span></p>
  {#if loadError}<p data-testid="people-error" role="alert">{loadError}</p>{/if}

  <form data-testid="person-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={name} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if error}<p data-testid="person-form-error" role="alert">{error}</p>{/if}
  </form>

  {#if people.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <ul data-testid="people-list">
      {#each people as p (p.id)}
        <li data-testid="person-row-{p.id}">
          <span data-testid="person-name" style="white-space: pre">{p.name}</span>
          <span data-testid="person-grade">{p.grade}</span>
          <span>claimed <span data-testid="person-claimed">{money(claimedCents(p.claims))}</span></span>
          <span>due <span data-testid="person-due-total">{dueText(personDue(p))}</span></span>
          <button type="button" data-testid="person-edit-{p.id}" onclick={() => startEdit(p)}>Edit</button>
          <Claims personId={p.id} claims={p.claims} rates={rates} grade={p.grade} onchange={(claims) => setClaims(p.id, claims)} />
        </li>
      {/each}
    </ul>
  {/if}
</section>
