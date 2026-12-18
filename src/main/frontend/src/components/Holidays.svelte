<script lang="ts">
  import { session } from '../state/session.svelte';
  import { DATE } from '../api/rates';
  import { addHoliday, getHolidays } from '../api/holidays';

  const sheet = session.sheet;

  let holidays = $state<string[]>([]);
  let date = $state('');
  let error = $state('');
  let saving = $state(false);

  $effect(() => {
    getHolidays(sheet).then((h) => (holidays = h)).catch(() => (error = 'Could not load the holidays.'));
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const wanted = date.trim();
    if (!DATE.test(wanted)) {
      error = 'Type a date (YYYY-MM-DD).';
      return;
    }
    if (holidays.includes(wanted)) {
      error = `${wanted} is already a holiday.`;
      return;
    }
    saving = true;
    try {
      holidays = await addHoliday(sheet, wanted);
      date = '';
    } catch {
      error = `Could not add ${wanted}: it may already be a holiday.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="holidays">
  <h3>Holidays</h3>
  <ul data-testid="holiday-list">
    {#each holidays as h (h)}
      <li data-testid={`holiday-row-${h}`}>{h}</li>
    {/each}
  </ul>
  <form data-testid="holiday-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Date
      <input data-testid="holiday-date" placeholder="YYYY-MM-DD" bind:value={date} />
    </label>
    <button type="submit" data-testid="holiday-add" disabled={saving}>Add holiday</button>
    {#if error}<p data-testid="holiday-error" role="alert">{error}</p>{/if}
  </form>
</section>
