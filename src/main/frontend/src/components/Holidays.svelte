<script lang="ts">
  import { holidays, addHoliday } from '../holidays.svelte';

  let { sheet }: { sheet: string } = $props();

  let date = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await addHoliday(sheet, date);
      date = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="holidays">
  <h3>Holidays</h3>
  <form data-testid="holiday-form" onsubmit={submit}>
    <label>Date <input data-testid="holiday-date" placeholder="YYYY-MM-DD" bind:value={date} oninput={() => (error = '')} /></label>
    <button type="submit" data-testid="holiday-add" disabled={saving}>Add holiday</button>
    {#if error}<p role="alert" data-testid="holiday-error">{error}</p>{/if}
  </form>
  <ul data-testid="holiday-list">
    {#each holidays.list as day (day)}
      <li data-testid="holiday-row-{day}">{day}</li>
    {/each}
  </ul>
</section>
