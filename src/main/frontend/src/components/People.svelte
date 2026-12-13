<script lang="ts">
  import { getJson, HttpError, postJson, putJson } from '../api/http';
  import { cents, formatCents } from '../money';
  import Claims, { claimDueCents, counts, type Claim } from './Claims.svelte';
  import Rates, { rateOn, type Rate } from './Rates.svelte';
  import { session } from '../session.svelte';

  /** `version` goes up with every save; an editor saves against the version it loaded. */
  type Person = { id: number; name: string; grade: string; version: number; claims: Claim[] };

  let { sheet }: { sheet: string } = $props();

  const GRADES = ['A', 'B', 'C'];

  let people = $state<Person[]>([]);
  let rates = $state<Rate[]>([]);
  let loadError = $state('');
  let editingId = $state<number | null>(null);
  /** The version of the person the editor loaded. */
  let editingVersion = 0;
  let formName = $state('');
  let formGrade = $state('A');
  let formError = $state('');
  let saving = $state(false);

  function claimed(person: Person): number {
    return person.claims.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0);
  }

  const claimedTotal = $derived(people.reduce((sum, p) => sum + claimed(p), 0));

  /**
   * A person's due-total in cents: the sum of the already-rounded due figures of the claims that
   * count (a claim with no figure adds nothing), 0 with none. It is null (n/a) when the grade has
   * no rate in force on the sheet's today, unless a counting settled claim keeps a fixed figure.
   */
  function dueTotal(person: Person): number | null {
    const counted = person.claims.filter(counts);
    const hasRateToday = rateOn(rates, person.grade, session.today) !== null;
    if (!hasRateToday && !counted.some((c) => c.settledDue !== null)) return null;
    return counted.reduce(
      (sum, c) => sum + (claimDueCents(c, rateOn(rates, person.grade, c.date)) ?? 0),
      0,
    );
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
    editingVersion = person.version;
    formError = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    // a second submit before the first has answered is dropped, so it stores nothing twice
    if (saving) return;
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
        const saved = await putJson<Person>(`${base}/${editingId}`, { ...body, version: editingVersion });
        people = people.map((p) => (p.id === saved.id ? saved : p));
      }
      resetForm();
    } catch (err) {
      if (err instanceof HttpError && err.status === 412 && err.body) {
        // saved by someone else since the editor opened: show what is stored now
        const current = err.body as Person;
        people = people.map((p) => (p.id === current.id ? current : p));
        if (editingId === current.id) {
          formName = current.name;
          formGrade = current.grade;
          editingVersion = current.version;
        }
        formError = 'Someone else saved this person since you opened it; these are the current values.';
        return;
      }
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
          <Claims {sheet} personId={person.id} claims={person.claims} rateFor={(date) => rateOn(rates, person.grade, date)} onsaved={claimSaved} />
        </li>
      {/each}
    </ul>
  {/if}
</section>
