<script lang="ts">
  import { holidays, addHoliday } from '../holidays.svelte';
  import { DATE } from '../rates.svelte';

  let date = $state('');
  let error = $state('');
  let submitting = false; // a submit is waiting for its answer: a second one is dropped

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (submitting) return;
    error = '';
    const d = date.trim();
    if (!DATE.test(d)) {
      error = 'Type a holiday as YYYY-MM-DD.';
      return;
    }
    if (holidays.list.includes(d)) {
      error = 'That date is already a holiday.';
      return;
    }
    submitting = true;
    try {
      await addHoliday(d);
      date = '';
    } catch {
      error = 'The holiday could not be added.';
    } finally {
      submitting = false;
    }
  }
</script>

<section data-testid="holidays">
  <h2>Holidays</h2>
  <form data-testid="holiday-form" onsubmit={submit}>
    <label>Date <input type="date" data-testid="holiday-date" bind:value={date} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="holiday-add">Add holiday</button>
    {#if error}<p data-testid="holiday-error" role="alert">{error}</p>{/if}
  </form>
  <ul data-testid="holidays-list">
    {#each holidays.list as d (d)}
      <li data-testid="holiday-row-{d}">{d}</li>
    {/each}
  </ul>
</section>
