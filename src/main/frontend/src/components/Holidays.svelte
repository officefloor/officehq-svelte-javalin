<script lang="ts">
  import { holidays, addHoliday } from '../holidays.svelte';

  let { sheet }: { sheet: string } = $props();

  let date = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const d = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      error = 'Type the holiday as a date, yyyy-mm-dd.';
      return;
    }
    if (holidays.list.some((h) => h.date === d)) {
      error = 'That date is already a holiday.';
      return;
    }
    saving = true;
    try {
      await addHoliday(sheet, d);
      date = '';
    } catch {
      error = 'Could not add that holiday: it may already be on the list.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="holidays">
  <h3>Holidays</h3>
  <p>A claim's due-by counts business days past holidays. Adding one works out again the due-by of every claim not settled or void that is due on or after it.</p>
  <ul data-testid="holidays-list">
    {#each holidays.list as h (h.date)}
      <li data-testid="holiday-row-{h.date}">{h.date}</li>
    {/each}
  </ul>
  <form data-testid="holiday-form" onsubmit={submit}>
    <label>
      Date
      <input data-testid="holiday-date" placeholder="yyyy-mm-dd" bind:value={date} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="holiday-add" disabled={saving}>Add holiday</button>
    {#if error}<p data-testid="holiday-error" role="alert">{error}</p>{/if}
  </form>
</section>
