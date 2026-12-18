<script lang="ts">
  import { session } from '../state/session.svelte';
  import { GRADES, type Grade } from '../api/people';
  import { DATE, PCT, rateOn, setRate, type Rates } from '../api/rates';

  let { rates, onchange }: { rates: Rates; onchange: (rates: Rates) => void } = $props();

  let grade = $state<Grade>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered stores nothing more
    error = '';
    const wanted = pct.trim();
    if (!PCT.test(wanted)) {
      error = 'Type a percent of 0.00 or more, with up to two decimals.';
      return;
    }
    const fromDate = from.trim();
    if (fromDate && !DATE.test(fromDate)) {
      error = 'Type the from-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    const toDate = to.trim();
    if (toDate && !DATE.test(toDate)) {
      error = 'Type the to-date as YYYY-MM-DD, or leave it blank.';
      return;
    }
    if (toDate && fromDate && toDate < fromDate) {
      error = 'The to-date must not be before the from-date.';
      return;
    }
    saving = true;
    try {
      onchange(await setRate(session.sheet, grade, wanted, fromDate || null, toDate || null));
      pct = '';
      from = '';
      to = '';
    } catch {
      error = `Could not set the rate for grade ${grade}.`;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <ul data-testid="rates-list">
    {#each GRADES as g (g)}
      <li>
        Grade {g}, in force today: <span data-testid="rate-current-{g}">{rateOn(rates, g, session.today) ?? 'n/a'}</span>
        <ul>
          {#each rates.filter((r) => r.grade === g) as r (r.from)}
            <li data-testid="rate-row-{g}-{r.from ?? 'start'}">
              <span data-testid="rate-pct">{r.pct}</span>% from {r.from ?? 'the start'}{#if r.to}
                through <span data-testid="rate-to">{r.to}</span>{/if}
            </li>
          {/each}
        </ul>
      </li>
    {/each}
  </ul>

  <form data-testid="rate-form" onsubmit={submit} oninput={() => (error = '')}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>
      Rate (%)
      <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} />
    </label>
    <label>
      From (blank: from the start)
      <input type="date" data-testid="rate-form-from" bind:value={from} />
    </label>
    <label>
      To (blank: no end)
      <input type="date" data-testid="rate-form-to" bind:value={to} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p data-testid="rate-form-error" role="alert">{error}</p>{/if}
  </form>
</section>
