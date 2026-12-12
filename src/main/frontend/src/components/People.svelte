<script lang="ts">
  import { HttpError, isPersonRetired } from '../api/http';
  import { session } from '../session.svelte';
  import {
    people, view, loadPeople, liveClaims, addPerson, quickAdd, updatePerson, StalePersonError, GRADES, gradeOf, type Grade, type Person,
  } from '../people.svelte';
  import { claims, loadClaims, claimsOf, sumAmounts, AMOUNT } from '../claims.svelte';
  import { loadRates, personDueCents, showDue, showHundredths, overdueOf } from '../rates.svelte';
  import PersonRow from './PersonRow.svelte';
  import Rates from './Rates.svelte';
  import Periods from './Periods.svelte';
  import { loadPeriods } from '../periods.svelte';
  import Settings from './Settings.svelte';
  import Summary from './Summary.svelte';
  import { loadSettings } from '../settings.svelte';

  // Retired people have no row unless "show retired" is on; their claims count in every total.
  const shown = $derived(view.showRetired ? people.list : people.list.filter((p) => p.retiredFrom === null));

  // A held person's OPEN claims count in no total.
  const claimedTotal = $derived(sumAmounts(people.list.flatMap((p) => liveClaims(p, claimsOf(p.id)))));

  // Everyone's due-total added up; a person whose due-total is n/a is skipped.
  const dueTotal = $derived.by(() => {
    let cents = 0n;
    for (const p of people.list) {
      cents += personDueCents(liveClaims(p, claimsOf(p.id)), p) ?? 0n;
    }
    return showDue(cents);
  });

  // Everyone's overdue claims that count, and their dues added up.
  const overdue = $derived.by(() => {
    let count = 0;
    let cents = 0n;
    for (const p of people.list) {
      const o = overdueOf(liveClaims(p, claimsOf(p.id)), p);
      count += o.count;
      cents += o.cents;
    }
    return { count, total: showHundredths(cents) };
  });

  let editingId = $state<number | null>(null);
  // The version of the person the editor loaded; a save is refused if the store has moved on.
  let editingVersion = 0;
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;
  let name = $state('');
  let grade = $state<Grade>('A');
  // The date the edited grade applies from; blank is the sheet's today.
  let gradeFrom = $state('');
  let formError = $state('');

  // Every load of a sheet (including re-loading the same one) re-reads its people.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    reset();
    quickName = '';
    quickAmount = '';
    quickError = '';
    Promise.all([loadClaims(sheet), loadPeople(sheet), loadRates(sheet), loadPeriods(sheet), loadSettings(sheet)])
      .catch(() => (formError = 'Could not read the people on this sheet.'));
  });

  let quickName = $state('');
  let quickAmount = $state('');
  let quickError = $state('');
  let quickSubmitting = false;

  async function submitQuick(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (quickSubmitting) return;
    quickError = '';
    if (!quickName.trim()) {
      quickError = 'A name is required.';
      return;
    }
    const amount = quickAmount.trim();
    if (!amount) {
      quickError = 'An amount is required.';
      return;
    }
    if (!AMOUNT.test(amount)) {
      quickError = 'The amount must be 0.00 or more, with up to two decimals.';
      return;
    }
    quickSubmitting = true;
    try {
      await quickAdd(quickName, amount);
      quickName = '';
      quickAmount = '';
    } catch (e) {
      const message = e instanceof HttpError ? (e.body as { title?: string } | null)?.title : undefined;
      quickError = isPersonRetired(e)
        ? 'Could not add the claim: the person is retired before that date.'
        : message ? `${message}.` : 'Could not add the claim.';
    } finally {
      quickSubmitting = false;
    }
  }

  function reset(): void {
    editingId = null;
    name = '';
    grade = 'A';
    gradeFrom = '';
    formError = '';
  }

  function openEditor(p: Person): void {
    editingId = p.id;
    editingVersion = p.version;
    name = p.name;
    grade = gradeOf(p) ?? 'A';
    gradeFrom = '';
    formError = '';
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    if (!name.trim()) {
      formError = 'A name is required.';
      return;
    }
    const from = gradeFrom.trim();
    if (editingId !== null && from && !/^\d{4}-\d{2}-\d{2}$/.test(from)) {
      formError = 'Type the from-date as yyyy-mm-dd.';
      return;
    }
    submitting = true;
    try {
      if (editingId === null) {
        await addPerson(name, grade);
      } else {
        await updatePerson(editingId, name, grade, from, editingVersion);
      }
      reset();
    } catch (e) {
      if (e instanceof StalePersonError) {
        // Show what is stored now; the editor stays on the version it loaded, so saving again
        // needs the editor opened again.
        name = e.current.name;
        grade = gradeOf(e.current) ?? 'A';
        formError = 'Someone else has saved this person since you opened it. Open it again to edit.';
        return;
      }
      if (e instanceof HttpError && e.status === 409) {
        formError = 'That name is already in use on this sheet.';
        return;
      }
      formError = editingId === null ? 'Could not add the person.' : 'Could not save the person.';
    } finally {
      submitting = false;
    }
  }
</script>

<Rates />

<Periods />

<Settings />

<Summary />

<section data-testid="people">
  <h2>People</h2>
  <form data-testid="person-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Name <input data-testid="person-form-name" bind:value={name} /></label>
    <label>Grade
      <select data-testid="person-form-grade" bind:value={grade} onchange={() => (formError = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    {#if editingId !== null}
      <label>Grade from
        <input data-testid="person-form-grade-from" placeholder="today" bind:value={gradeFrom} />
      </label>
    {/if}
    <button type="submit" data-testid="person-form-submit">{editingId === null ? 'Add person' : 'Save'}</button>
    {#if editingId !== null}
      <button type="button" data-testid="person-form-cancel" onclick={reset}>Cancel</button>
    {/if}
    {#if formError}<p data-testid="person-form-error" role="alert">{formError}</p>{/if}
  </form>

  <form data-testid="quick-add" onsubmit={submitQuick} oninput={() => (quickError = '')}>
    <label>Name <input data-testid="quick-name" bind:value={quickName} /></label>
    <label>Amount <input data-testid="quick-amount" inputmode="decimal" bind:value={quickAmount} /></label>
    <button type="submit" data-testid="quick-submit">Quick add</button>
    {#if quickError}<p data-testid="quick-error" role="alert">{quickError}</p>{/if}
  </form>

  <p>Claimed total: <strong data-testid="rollup-claimed-total">{claimedTotal}</strong></p>
  <p>Due total: <strong data-testid="rollup-due-total">{dueTotal}</strong></p>
  <p>Overdue: <strong data-testid="rollup-overdue-count">{overdue.count}</strong>
    totalling <strong data-testid="rollup-overdue-total">{overdue.total}</strong></p>

  <label><input type="checkbox" data-testid="show-retired" bind:checked={view.showRetired} /> Show retired</label>

  <ul data-testid="people-list">
    {#each shown as p (p.id)}
      <PersonRow person={p} claims={claimsOf(p.id)} onEdit={openEditor} />
    {/each}
  </ul>
</section>
