<script lang="ts">
  import { session } from '../session.svelte';
  import { people, type Person } from '../people.svelte';
  import { postJson } from '../api/http';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let date = $state('');
  let formError = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const d = date.trim();
    if (!DATE.test(d)) {
      formError = 'Type the holiday as yyyy-mm-dd.';
      return;
    }
    if (people.holidays.includes(d)) {
      formError = 'That date is already a holiday.';
      return;
    }
    saving = true;
    try {
      // Adding a holiday re-fixes the due-by of claims due on or after it, so the people come back too.
      const res = await postJson<{ holidays: string[]; people: Person[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/holidays`, { date: d });
      people.holidays = res.holidays;
      people.list = res.people;
    } catch {
      formError = 'The holiday could not be added: it may already be on the list.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="holidays">
  <h2>Holidays</h2>
  <ul data-testid="holidays-list">
    {#each people.holidays as h (h)}
      <li data-testid="holiday-row-{h}">{h}</li>
    {/each}
  </ul>
  <form data-testid="holiday-form" onsubmit={submit}>
    <label>
      Holiday (yyyy-mm-dd)
      <input data-testid="holiday-date" bind:value={date} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="holiday-add" disabled={saving}>Add holiday</button>
    {#if formError}<p data-testid="holiday-error">{formError}</p>{/if}
  </form>
</section>
