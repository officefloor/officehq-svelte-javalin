<script lang="ts">
  import { getJson, postJson, HttpError } from '../api/http';
  import { cents, formatCents } from '../money';
  import Claims, { claimDueCents, counts, type Claim } from './Claims.svelte';
  import Rates, { grades, rateOn, sameKey, type Grade, type Rate } from './Rates.svelte';
  import { session } from '../session.svelte';

  // The people on the active sheet. `loaded` changes on every sheet load, so loading the same id
  // again re-reads the list from the store.
  let { sheetId, loaded }: { sheetId: string; loaded: number } = $props();

  type Person = { id: number; name: string; grade: Grade; version: number };

  let people = $state<Person[]>([]);
  let claims = $state<Claim[]>([]); // every claim on the sheet, newest first
  let rateList = $state<Rate[]>([]);
  let listError = $state('');
  let editingId = $state<number | null>(null);
  let editingVersion = 0; // the version of the person the editor loaded
  let formName = $state('');
  let formGrade = $state<Grade>('A');
  let formError = $state('');
  let saving = $state(false);

  const base = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/people`);
  const claimsBase = $derived(`/api/sheets/${encodeURIComponent(sheetId)}/claims`);

  const claimsByPerson = $derived.by(() => {
    const by = new Map<number, Claim[]>();
    for (const c of claims) {
      const list = by.get(c.personId);
      if (list) list.push(c);
      else by.set(c.personId, [c]);
    }
    return by;
  });
  const claimedByPerson = $derived.by(() => {
    const by = new Map<number, number>();
    for (const c of claims) if (counts(c)) by.set(c.personId, (by.get(c.personId) ?? 0) + cents(c.amount));
    return by;
  });
  const claimedTotal = $derived(claims.reduce((sum, c) => sum + (counts(c) ? cents(c.amount) : 0), 0));
  // The rate in force on the sheet's today for each grade.
  const rates = $derived(new Map(grades.map((g) => [g, rateOn(rateList, g, session.today)])));
  // A person's due-total: the sum of their counting claims' already-rounded figures (a settled claim's
  // frozen figure, otherwise its live one); 0.00 with nothing that counts. When their grade has no rate
  // today it is null (n/a) unless a settled claim keeps a frozen figure: then the figures there are.
  const dueByPerson = $derived.by(() => {
    const by = new Map<number, number | null>();
    for (const p of people) {
      const gradeRates = rateList.filter((r) => r.grade === p.grade);
      let sum = 0;
      let frozen = false;
      for (const c of claimsByPerson.get(p.id) ?? []) {
        if (!counts(c)) continue;
        if (c.status === 'SETTLED' && c.due !== null) frozen = true;
        sum += claimDueCents(c, gradeRates) ?? 0;
      }
      by.set(p.id, rates.get(p.grade) === undefined && !frozen ? null : sum);
    }
    return by;
  });
  const dueTotal = $derived([...dueByPerson.values()].reduce<number>((sum, d) => sum + (d ?? 0), 0));

  function showDue(due: number | null | undefined): string {
    return due == null ? 'n/a' : formatCents(due);
  }

  function rateSet(saved: Rate): void {
    rateList = [...rateList.filter((r) => !sameKey(r, saved)), saved];
  }

  function claimSaved(saved: Claim): void {
    if (claims.some((c) => c.id === saved.id)) claims = claims.map((c) => (c.id === saved.id ? saved : c));
    else claims = [saved, ...claims];
  }

  $effect(() => {
    const path = base;
    const claimsPath = claimsBase;
    const ratesPath = `/api/sheets/${encodeURIComponent(sheetId)}/rates`;
    void loaded;
    let current = true;
    people = [];
    claims = [];
    rateList = [];
    listError = '';
    resetForm();
    Promise.all([getJson<Person[]>(path), getJson<Claim[]>(claimsPath), getJson<Rate[]>(ratesPath)])
      .then(([list, claimList, rateRows]) => {
        if (current) {
          people = list;
          claims = claimList;
          rateList = rateRows;
        }
      })
      .catch(() => {
        if (current) listError = 'The people could not be loaded.';
      });
    return () => {
      current = false;
    };
  });

  function resetForm(): void {
    editingId = null;
    formName = '';
    formGrade = 'A';
    formError = '';
  }

  function openEditor(person: Person): void {
    editingId = person.id;
    formName = person.name;
    formGrade = person.grade;
    editingVersion = person.version;
    formError = '';
  }

  // Someone else saved the person being edited: show what the store holds now in the row and form.
  async function showCurrent(path: string, id: number): Promise<void> {
    try {
      const list = await getJson<Person[]>(path);
      if (path !== base) return;
      people = list;
      const current = list.find((p) => p.id === id);
      if (current && editingId === id) {
        formName = current.name;
        formGrade = current.grade;
        editingVersion = current.version;
      }
    } catch {
      // the error already shown stands; the values are re-read on the next load
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const name = formName.trim();
    if (!name) {
      formError = 'Type a name.';
      return;
    }
    const taken = people.some((p) => p.id !== editingId && p.name.toLowerCase() === name.toLowerCase());
    if (taken) {
      formError = 'That name is already in use on this sheet.';
      return;
    }
    const id = editingId;
    const body = id === null ? { name, grade: formGrade } : { name, grade: formGrade, version: editingVersion };
    const path = base;
    saving = true;
    try {
      if (id === null) {
        const added = await postJson<Person>(path, body);
        if (path === base) people.push(added);
      } else {
        const saved = await postJson<Person>(`${path}/${id}`, body);
        if (path === base) people = people.map((p) => (p.id === saved.id ? saved : p));
      }
      if (path === base) resetForm();
    } catch (e) {
      if (path !== base) return;
      if (e instanceof HttpError && e.status === 412) {
        formError = 'Someone else has saved this person since you opened it; these are the current values.';
        await showCurrent(path, id!);
      } else if (e instanceof HttpError && e.status === 409) formError = 'That name is already in use on this sheet.';
      else formError = id === null ? 'The person could not be added.' : 'The person could not be saved.';
    } finally {
      saving = false;
    }
  }
</script>

<Rates {sheetId} rates={rateList} today={session.today} onset={rateSet} />

<section data-testid="people">
  <h2>People</h2>

  <form data-testid="person-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="person-form-name" bind:value={formName} oninput={() => (formError = '')} />
    </label>
    <label>
      Grade
      <select data-testid="person-form-grade" bind:value={formGrade} onchange={() => (formError = '')}>
        {#each grades as g (g)}
          <option value={g}>{g}</option>
        {/each}
      </select>
    </label>
    <button type="submit" data-testid="person-form-submit" disabled={saving}>
      {editingId === null ? 'Add person' : 'Save'}
    </button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={resetForm}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error">{formError}</p>{/if}
  </form>

  {#if listError}<p data-testid="people-error">{listError}</p>{/if}

  <p>Claimed in total: <strong data-testid="rollup-claimed-total">{formatCents(claimedTotal)}</strong></p>
  <p>Due in total: <strong data-testid="rollup-due-total">{formatCents(dueTotal)}</strong></p>

  <table data-testid="people-list">
    <thead>
      <tr><th>Name</th><th>Grade</th><th>Claimed</th><th>Due</th><th></th><th>Claims</th></tr>
    </thead>
    <tbody>
      {#each people as person (person.id)}
        <tr data-testid="person-row-{person.id}">
          <td data-testid="person-name" style="white-space: pre">{person.name}</td>
          <td data-testid="person-grade">{person.grade}</td>
          <td data-testid="person-claimed">{formatCents(claimedByPerson.get(person.id) ?? 0)}</td>
          <td data-testid="person-due-total">{showDue(dueByPerson.get(person.id))}</td>
          <td>
            <button type="button" data-testid="person-edit-{person.id}" onclick={() => openEditor(person)}>Edit</button>
          </td>
          <td>
            <Claims {sheetId} personId={person.id} claims={claimsByPerson.get(person.id) ?? []} rates={rateList.filter((r) => r.grade === person.grade)} onsaved={claimSaved} />
          </td>
        </tr>
      {/each}
    </tbody>
  </table>
</section>
