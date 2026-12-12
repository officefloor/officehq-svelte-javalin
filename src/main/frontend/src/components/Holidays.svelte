<script lang="ts">
  import { session } from '../session.svelte';
  import { holidays, addHoliday, loadHolidays } from '../holidays.svelte';

  let date = $state('');
  let formError = $state('');
  // A submit still waiting for its answer: a second submit meanwhile is ignored.
  let submitting = false;

  // Every load of a sheet (including re-loading the same one) re-reads its holidays.
  $effect(() => {
    void session.loadCount;
    const sheet = session.sheet;
    date = '';
    formError = '';
    loadHolidays(sheet).catch(() => (formError = 'Could not read the holidays on this sheet.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    formError = '';
    const value = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || Number.isNaN(Date.parse(`${value}T00:00:00Z`))) {
      formError = 'The holiday must be a date, yyyy-mm-dd.';
      return;
    }
    if (holidays.list.includes(value)) {
      formError = 'That date is already a holiday.';
      return;
    }
    submitting = true;
    try {
      await addHoliday(value);
      date = '';
    } catch {
      formError = 'Could not add the holiday.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="holidays">
  <h2>Holidays</h2>
  <form data-testid="holiday-form" onsubmit={submit} oninput={() => (formError = '')}>
    <label>Date <input data-testid="holiday-date" type="date" bind:value={date} /></label>
    <button type="submit" data-testid="holiday-add">Add holiday</button>
    {#if formError}<p data-testid="holiday-error" role="alert">{formError}</p>{/if}
  </form>
  <ul data-testid="holidays-list">
    {#each holidays.list as h (h)}
      <li data-testid="holiday-row-{h}">{h}</li>
    {/each}
  </ul>
</section>
