<script lang="ts">
  import { GRADES } from '../people.svelte';
  import { rates, rateOn, setRate } from '../rates.svelte';
  import { session } from '../session.svelte';

  let { sheet }: { sheet: string } = $props();

  let grade = $state<string>('A');
  let pct = $state('');
  let from = $state('');
  let to = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await setRate(sheet, grade, pct, from, to);
      pct = '';
      from = '';
      to = '';
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="rates">
  <h2>Rates</h2>
  <form data-testid="rate-form" onsubmit={submit}>
    <label>
      Grade
      <select data-testid="rate-form-grade" bind:value={grade} onchange={() => (error = '')}>
        {#each GRADES as g (g)}<option value={g}>{g}</option>{/each}
      </select>
    </label>
    <label>Rate % <input data-testid="rate-form-pct" inputmode="decimal" bind:value={pct} oninput={() => (error = '')} /></label>
    <label>
      From
      <input data-testid="rate-form-from" placeholder="YYYY-MM-DD (blank: always)" bind:value={from} oninput={() => (error = '')} />
    </label>
    <label>
      To
      <input data-testid="rate-form-to" placeholder="YYYY-MM-DD (blank: no end)" bind:value={to} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="rate-form-submit" disabled={saving}>Set rate</button>
    {#if error}<p role="alert" data-testid="rate-form-error">{error}</p>{/if}
  </form>

  <ul data-testid="rate-list">
    {#each GRADES as g (g)}
      {@const current = rateOn(g, session.today)}
      <li>
        Grade {g}: <span data-testid="rate-current-{g}">{current ?? 'n/a'}</span>
        <ul>
          {#each rates.list.filter((r) => r.grade === g) as r (r.from ?? 'start')}
            <li data-testid="rate-row-{g}-{r.from ?? 'start'}">
              <span data-testid="rate-pct">{r.pct}</span>%
              from <span data-testid="rate-from">{r.from ?? 'the start'}</span>
              {#if r.to !== null}through <span data-testid="rate-to">{r.to}</span>{/if}
            </li>
          {/each}
        </ul>
      </li>
    {/each}
  </ul>
</section>
