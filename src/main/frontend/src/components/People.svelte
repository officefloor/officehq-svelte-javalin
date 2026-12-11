<script lang="ts">
  import { onMount } from 'svelte';
  import { HttpError } from '../api/http';
  import { counts, formatCents, listClaims, toCents, type Claim } from '../api/claims';
  import PersonClaims from './PersonClaims.svelte';
  import Rates from './Rates.svelte';
  import { applyRate, listRates, type Rate } from '../api/rates';
  import { GRADES, addPerson, listPeople, updatePerson, type Grade, type Person } from '../api/people';

  // The people on one loaded sheet. The parent re-mounts this for every sheet load, so the list is
  // re-read from the store each time.
  let { sheetId }: { sheetId: string } = $props();

  let people = $state<Person[]>([]);
  let listError = $state('');
  // Every claim on the sheet, newest first.
  let claims = $state<Claim[]>([]);

  const claimsByPerson = $derived.by(() => {
    const by = new Map<number, Claim[]>();
    for (const claim of claims) {
      const list = by.get(claim.personId);
      if (list) list.push(claim);
      else by.set(claim.personId, [claim]);
    }
    return by;
  });

  /** A person's claimed: the sum of their OPEN and SETTLED claims' amounts, in cents. */
  function claimedCents(personId: number): number {
    return (claimsByPerson.get(personId) ?? []).reduce((sum, c) => sum + (counts(c) ? toCents(c.amount) : 0), 0);
  }

  const claimedTotal = $derived(claims.reduce((sum, c) => sum + (counts(c) ? toCents(c.amount) : 0), 0));

  // The sheet's rate for each grade that has one, in hundredths of a percent (12.50% is 1250).
  let rates = $state<Rate[]>([]);
  const rateByGrade = $derived(new Map(rates.map((r) => [r.grade, toCents(r.pct)])));

  function rateSaved(saved: Rate): void {
    const i = rates.findIndex((r) => r.grade === saved.grade);
    if (i >= 0) rates[i] = saved;
    else rates.push(saved);
  }

  /** `cents` at the rate for `grade`, in cents; null when the grade has no rate. */
  function dueCents(cents: number, grade: Grade): number | null {
    const rate = rateByGrade.get(grade);
    return rate === undefined ? null : applyRate(cents, rate);
  }

  function formatDue(cents: number | null): string {
    return cents === null ? 'n/a' : formatCents(cents);
  }

  /**
   * A claim's due: the due fixed when it was settled, when it has one; otherwise its amount at its
   * person's grade's rate now (null when the grade has no rate).
   */
  function claimDueCents(claim: Claim, grade: Grade): number | null {
    if (claim.status === 'SETTLED' && claim.settledDue !== null) return toCents(claim.settledDue);
    return dueCents(toCents(claim.amount), grade);
  }

  /** A person's due-total: their claimed at their grade's rate; null when the grade has no rate. */
  function personDueCents(person: Person): number | null {
    return dueCents(claimedCents(person.id), person.grade);
  }

  // Everyone's due-total added up, skipping those with no rate.
  const dueTotal = $derived(people.reduce((sum, p) => sum + (personDueCents(p) ?? 0), 0));

  function claimSaved(saved: Claim): void {
    const i = claims.findIndex((c) => c.id === saved.id);
    if (i >= 0) claims[i] = saved;
    else claims.unshift(saved);
  }

  // The one person form: adds a person, or saves the person being edited (`editingId`).
  let editingId = $state<number | null>(null);
  let name = $state('');
  let grade = $state<Grade>('A');
  let formError = $state('');
  let saving = $state(false);

  onMount(async () => {
    try {
      [people, claims, rates] = await Promise.all([listPeople(sheetId), listClaims(sheetId), listRates(sheetId)]);
    } catch {
      listError = 'Could not load the people on this sheet.';
    }
  });

  function resetForm(): void {
    editingId = null;
    name = '';
    grade = 'A';
    formError = '';
  }

  function openEditor(person: Person): void {
    editingId = person.id;
    name = person.name;
    grade = person.grade;
    formError = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    formError = '';
    if (name.trim() === '') {
      formError = 'A name is required.';
      return;
    }
    const input = { name, grade };
    saving = true;
    try {
      if (editingId === null) {
        const added = await addPerson(sheetId, input);
        people.push(added);
      } else {
        const saved = await updatePerson(sheetId, editingId, input);
        const i = people.findIndex((p) => p.id === saved.id);
        if (i >= 0) people[i] = saved;
      }
      resetForm();
    } catch (e) {
      formError =
        e instanceof HttpError && e.status === 409
          ? 'That name is already in use on this sheet.'
          : editingId === null ? 'Could not add this person.' : 'Could not save this person.';
    } finally {
      saving = false;
    }
  }
</script>

<Rates {sheetId} {rates} onsaved={rateSaved} />

<section data-testid="people">
  <h3>People</h3>

  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each GRADES as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save person'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={resetForm}>Cancel</button>
    {/if}
    {#if formError}
      <p role="alert" data-testid="person-form-error">{formError}</p>
    {/if}
  </form>

  {#if listError}
    <p role="alert" data-testid="people-error">{listError}</p>
  {:else if people.length === 0}
    <p data-testid="home-empty">Nothing here yet.</p>
  {:else}
    <table data-testid="people-list">
      <thead>
        <tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th></th><th>Claims</th></tr>
      </thead>
      <tbody>
        {#each people as person (person.id)}
          <tr data-testid="person-row-{person.id}">
            <td data-testid="person-name">{person.name}</td>
            <td data-testid="person-grade">{person.grade}</td>
            <td data-testid="person-claimed">{formatCents(claimedCents(person.id))}</td>
            <td data-testid="person-due-total">{formatDue(personDueCents(person))}</td>
            <td>
              <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>
                Edit
              </button>
            </td>
            <td>
              <PersonClaims
                {sheetId}
                personId={person.id}
                claims={claimsByPerson.get(person.id) ?? []}
                due={(claim) => formatDue(claimDueCents(claim, person.grade))}
                onsaved={claimSaved}
              />
            </td>
          </tr>
        {/each}
      </tbody>
    </table>
  {/if}

  <p>Claimed total <strong data-testid="rollup-claimed-total">{formatCents(claimedTotal)}</strong></p>
  <p>Due total <strong data-testid="rollup-due-total">{formatCents(dueTotal)}</strong></p>
</section>
