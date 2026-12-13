<script lang="ts">
  import { getJson, HttpError, postJson, putJson } from '../api/http';
  import { cents, dueCents, formatCents } from '../money';
  import Claims, { counts, type Claim } from './Claims.svelte';
  import Rates, { type Rate } from './Rates.svelte';

  type Person = { id: number; name: string; grade: string; claims: Claim[] };

  let { sheet }: { sheet: string } = $props();

  const GRADES = ['A', 'B', 'C'];

  let people = $state<Person[]>([]);
  let rates = $state<Rate[]>([]);
  let loadError = $state('');
  let editingId = $state<number | null>(null);
  let formName = $state('');
  let formGrade = $state('A');
  let formError = $state('');
  let saving = $state(false);

  function claimed(person: Person): number {
    return person.claims.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0);
  }

  const claimedTotal = $derived(people.reduce((sum, p) => sum + claimed(p), 0));

  /** Each grade's rate; a grade with none is absent, and its due shows n/a. */
  const rateOf = $derived(new Map(rates.map((r) => [r.grade, r.rate])));

  /** A person's due-total in cents: their claimed times their grade's rate, or null with no rate. */
  function dueTotal(person: Person): number | null {
    const rate = rateOf.get(person.grade);
    return rate === undefined ? null : dueCents(claimed(person), rate);
  }

  function showDue(due: number | null): string {
    return due === null ? 'n/a' : formatCents(due);
  }

  /** The sheet's due-total: everyone's due-total added up, skipping those that are n/a. */
  const dueTotalAll = $derived(people.reduce((sum, p) => sum + (dueTotal(p) ?? 0), 0));

  /** Put a saved claim in its person's list: replaced in place, or a new one first (newest first). */
  function claimSaved(claim: Claim): void {
    const person = people.find((p) => p.id === claim.personId);
    if (!person) return;
    const at = person.claims.findIndex((c) => c.id === claim.id);
    if (at >= 0) person.claims[at] = claim;
    else person.claims.unshift(claim);
  }

  const base = $derived(`/api/sheets/${encodeURIComponent(sheet)}/people`);

  $effect(() => {
    const url = base;
    const ratesUrl = `/api/sheets/${encodeURIComponent(sheet)}/rates`;
    loadError = '';
    Promise.all([getJson<Person[]>(url), getJson<Rate[]>(ratesUrl)])
      .then(([list, loaded]) => {
        if (url !== base) return;
        rates = loaded;
        people = list;
      })
      .catch(() => (loadError = 'The people could not be loaded.'));
  });

  function resetForm(): void {
    editingId = null;
    formName = '';
    formGrade = 'A';
  }

  function openEditor(person: Person): void {
    editingId = person.id;
    formName = person.name;
    formGrade = person.grade;
    formError = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    if (formName.trim() === '') {
      formError = 'A name is required.';
      return;
    }
    saving = true;
    try {
      const body = { name: formName.trim(), grade: formGrade };
      if (editingId === null) {
        const added = await postJson<Person>(base, body);
        people.push(added);
      } else {
        const saved = await putJson<Person>(`${base}/${editingId}`, body);
        people = people.map((p) => (p.id === saved.id ? saved : p));
      }
      resetForm();
    } catch (err) {
      formError =
        err instanceof HttpError && err.status === 409
          ? 'That name is already in use on this sheet.'
          : 'The person could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="people">
  <h3>People</h3>
  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={formName} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={formGrade} onchange={() => (formError = '')}>
        {#each GRADES as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save person'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={() => { resetForm(); formError = ''; }}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error" role="alert">{formError}</p>{/if}
  </form>

  <Rates {sheet} grades={GRADES} {rates} onsaved={(saved) => (rates = saved)} />

  <p>Claimed total <strong data-testid="rollup-claimed-total">{formatCents(claimedTotal)}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{formatCents(dueTotalAll)}</strong></p>

  {#if loadError}<p data-testid="people-error" role="alert">{loadError}</p>{/if}
  {#if people.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <ul data-testid="people-list">
      {#each people as person (person.id)}
        <li data-testid="person-row-{person.id}">
          <span data-testid="person-name" style="white-space: pre">{person.name}</span>
          <span data-testid="person-grade">{person.grade}</span>
          <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
          <span>Claimed <strong data-testid="person-claimed">{formatCents(claimed(person))}</strong></span>
          <span>Due <strong data-testid="person-due-total">{showDue(dueTotal(person))}</strong></span>
          <Claims {sheet} personId={person.id} claims={person.claims} rate={rateOf.get(person.grade) ?? null} onsaved={claimSaved} />
        </li>
      {/each}
    </ul>
  {/if}
</section>
