<script lang="ts">
  import { addHoliday, listHolidays } from '../api/holidays';

  // The sheet's holidays, with the entry that adds one. A claim's due-by, fixed when it is created,
  // counts its terms in business days, skipping weekends and the holidays on the sheet then. The list is read when the sheet is shown.
  // Adding a holiday re-fixes the due-by of each claim still running whose due-by is on or after it,
  // so `onadded` is told to re-read the claims.
  let { sheetId, onadded }: { sheetId: string; onadded?: () => void } = $props();

  let holidays = $state<string[]>([]);
  let date = $state('');
  let error = $state('');
  let saving = $state(false);

  const sorted = $derived([...holidays].sort());

  $effect(() => {
    const id = sheetId;
    listHolidays(id).then(
      (list) => {
        if (id === sheetId) holidays = list;
      },
      () => {},
    );
  });

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    const d = date.trim();
    if (!/^\d{4}-\d{2}-\d{2}$/.test(d)) {
      error = 'Type a holiday as YYYY-MM-DD.';
      return;
    }
    if (holidays.includes(d)) {
      error = `${d} is already a holiday.`;
      return;
    }
    saving = true;
    try {
      const added = await addHoliday(sheetId, d);
      holidays = [...holidays, added];
      date = '';
      onadded?.();
    } catch {
      error = `Could not add ${d} as a holiday.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="holidays">
  <h3>Holidays</h3>

  <form onsubmit={submit}>
    <label>
      Date
      <input type="date" data-testid="holiday-date" bind:value={date} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="holiday-add" disabled={saving}>Add holiday</button>
    {#if error}
      <p role="alert" data-testid="holiday-error">{error}</p>
    {/if}
  </form>

  <ul data-testid="holiday-list">
    {#each sorted as h (h)}
      <li data-testid="holiday-row-{h}">{h}</li>
    {/each}
  </ul>
</section>
