<script lang="ts">
  import { holidays, addHoliday } from '../state/holidays.svelte';

  let date = $state('');
  let error = $state('');
  // A submit waiting for its answer: another submit meanwhile is ignored, so it stores one record.
  let busy = false;

  const sorted = $derived([...holidays.list].sort());

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (busy) return;
    error = '';
    const d = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      error = 'Type the holiday\'s date (yyyy-mm-dd).';
      return;
    }
    busy = true;
    try {
      await addHoliday(d);
      date = '';
    } catch {
      error = 'Could not add the holiday: that date is already on the list.';
    } finally {
      busy = false;
    }
  }
</script>

<section data-testid="holidays">
  <h2>Holidays</h2>

  <form data-testid="holiday-form" onsubmit={submit}>
    <label>
      Date
      <input type="date" data-testid="holiday-date" bind:value={date} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="holiday-add">Add holiday</button>
    {#if error}<p data-testid="holiday-error" role="alert">{error}</p>{/if}
  </form>

  <ul data-testid="holiday-list">
    {#each sorted as h (h)}
      <li data-testid="holiday-row-{h}">{h}</li>
    {/each}
  </ul>
</section>
