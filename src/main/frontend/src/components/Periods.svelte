<script lang="ts">
  import { fig } from '../locale.svelte';
  import { session } from '../session.svelte';
  import { fiscalYear, money, people, periodClaimsCount, periodDueCents, type Period } from '../people.svelte';
  import { HttpError, postJson } from '../api/http';

  const DATE = /^\d{4}-\d{2}-\d{2}$/;

  let name = $state('');
  let from = $state('');
  let to = $state('');
  let cap = $state('');
  let formError = $state('');
  let saving = $state(false);
  /** The error of the last close or reopen refused, by period name. */
  let periodErrors = $state<Record<string, string>>({});
  let closing = $state<string | null>(null);

  async function close(p: Period, soft = false): Promise<void> {
    if (closing !== null) return; // a second press before the first has answered
    delete periodErrors[p.name];
    closing = p.name;
    try {
      people.periods = await postJson<Period[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/${encodeURIComponent(p.name)}/${soft ? 'soft-close' : 'close'}`, {});
    } catch (e) {
      periodErrors[p.name] = e instanceof HttpError && e.status === 403
        ? 'Your role may not close a period on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? (soft ? 'This period is already closed or soft-closed.' : 'This period is already closed.')
        : 'The period could not be closed.';
    } finally {
      closing = null;
    }
  }

  async function reopen(p: Period): Promise<void> {
    if (closing !== null) return; // a second press before the first has answered
    delete periodErrors[p.name];
    closing = p.name;
    try {
      people.periods = await postJson<Period[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/${encodeURIComponent(p.name)}/reopen`, {});
    } catch (e) {
      periodErrors[p.name] = e instanceof HttpError && e.status === 403
        ? 'Your role may not reopen a period on this sheet.'
        : e instanceof HttpError && e.status === 409
        ? (p.locked ? 'This period is locked; unlock it first.' : 'This period is not closed.')
        : 'The period could not be reopened.';
    } finally {
      closing = null;
    }
  }

  async function setLocked(p: Period, lock: boolean): Promise<void> {
    if (closing !== null) return; // a second press before the first has answered
    delete periodErrors[p.name];
    closing = p.name;
    try {
      people.periods = await postJson<Period[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/${encodeURIComponent(p.name)}/${lock ? 'lock' : 'unlock'}`, {});
    } catch (e) {
      periodErrors[p.name] = e instanceof HttpError && e.status === 403
        ? `Only a steward may ${lock ? 'lock' : 'unlock'} a period.`
        : e instanceof HttpError && e.status === 409
        ? (lock ? 'This period is already locked.' : 'This period is not locked.')
        : `The period could not be ${lock ? 'locked' : 'unlocked'}.`;
    } finally {
      closing = null;
    }
  }

  let genFrom = $state('');
  let genTo = $state('');
  let genError = $state('');
  /** How many periods the last generate made (null while none has run, or while one runs). */
  let generated = $state<number | null>(null);
  let generating = $state(false);

  async function generate(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return; // a second press before the first has answered
    genError = '';
    generated = null;
    const f = genFrom.trim();
    const t = genTo.trim();
    if (f !== '' && !DATE.test(f)) {
      genError = 'Type the from-date as yyyy-mm-dd, or leave it blank for today.';
      return;
    }
    if (!DATE.test(t)) {
      genError = 'Type the to-date as yyyy-mm-dd.';
      return;
    }
    if (t < (f === '' ? session.realToday : f)) {
      genError = 'The to-date must be on or after the from-date.';
      return;
    }
    generating = true;
    try {
      const res = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/generate`, { from: f, to: t });
      people.periods = res.periods;
      generated = res.made;
    } catch (e) {
      genError = e instanceof HttpError && e.status === 403
        ? 'Your role may not add periods on this sheet.'
        : e instanceof HttpError && e.status === 400
        ? 'The to-date must be on or after the from-date.'
        : 'The periods could not be generated.';
    } finally {
      generating = false;
    }
  }

  let fyYear = $state('');

  async function generateFy(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return; // a second press before the first has answered
    genError = '';
    generated = null;
    const y = fyYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Type the fiscal year as a four-digit year, yyyy.';
      return;
    }
    generating = true;
    try {
      const res = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/generate-fy`, { year: y });
      people.periods = res.periods;
      generated = res.made;
    } catch (e) {
      genError = e instanceof HttpError && e.status === 403
        ? 'Your role may not add periods on this sheet.'
        : e instanceof HttpError && e.status === 400
        ? 'Type the fiscal year as a four-digit year, yyyy.'
        : 'The periods could not be generated.';
    } finally {
      generating = false;
    }
  }

  let rolloverYear = $state('');
  let rolloverMade = $state<number | null>(null);
  let rolloverError = $state('');
  let rolling = $state(false);

  async function rollover(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (rolling) return; // a second press before the first has answered
    rolloverError = '';
    rolloverMade = null;
    const y = rolloverYear.trim();
    if (!/^\d{4}$/.test(y)) {
      rolloverError = 'Type the fiscal year as a four-digit year, yyyy.';
      return;
    }
    rolling = true;
    try {
      const res = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/rollover`, { year: y });
      people.periods = res.periods;
      rolloverMade = res.made;
    } catch (e) {
      rolloverError = e instanceof HttpError && e.status === 403
        ? 'Only a steward may roll the year over.'
        : e instanceof HttpError && e.status === 409
        ? 'That fiscal year has no periods.'
        : e instanceof HttpError && e.status === 400
        ? 'Type the fiscal year as a four-digit year, yyyy.'
        : 'The year could not be rolled over.';
    } finally {
      rolling = false;
    }
  }

  async function undoRollover(): Promise<void> {
    if (rolling) return; // a second press before the first has answered
    rolloverError = '';
    rolling = true;
    try {
      people.periods = await postJson<Period[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/rollover/undo`, {});
    } catch (e) {
      rolloverError = e instanceof HttpError && e.status === 403
        ? 'Only the steward who rolled the year over may undo it.'
        : e instanceof HttpError && e.status === 409
        ? 'The last rollover cannot be undone: it was already undone, made on an earlier day, or a claim now belongs to a period it made.'
        : 'The rollover could not be undone.';
    } finally {
      rolling = false;
    }
  }

  let quarterYear = $state('');

  async function generateQuarters(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (generating) return; // a second press before the first has answered
    genError = '';
    generated = null;
    const y = quarterYear.trim();
    if (!/^\d{4}$/.test(y)) {
      genError = 'Type the year as a four-digit year, yyyy.';
      return;
    }
    generating = true;
    try {
      const res = await postJson<{ made: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods/generate-quarters`, { year: y });
      people.periods = res.periods;
      generated = res.made;
    } catch (e) {
      genError = e instanceof HttpError && e.status === 403
        ? 'Your role may not add periods on this sheet.'
        : e instanceof HttpError && e.status === 400
        ? 'Type the year as a four-digit year, yyyy.'
        : 'The periods could not be generated.';
    } finally {
      generating = false;
    }
  }

  let openingText = $state('');
  let openingError = $state('');
  /** How many lines the last opening balances paste put through (null while none has run, or while one runs). */
  let openingAdded = $state<number | null>(null);
  let importingOpenings = $state(false);

  /** The opening balances paste: name,period,amount per line, each added to the person's carried figure for the period; all or nothing. */
  async function importOpenings(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (importingOpenings) return; // a second submit before the first has answered
    openingError = '';
    openingAdded = null;
    const lines = openingText.split(/\r?\n/).filter((l) => l.trim() !== '');
    if (lines.length === 0) {
      openingError = 'Paste at least one line of name,period,amount.';
      return;
    }
    importingOpenings = true;
    try {
      const res = await postJson<{ added: number; periods: Period[] }>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/openings/import`, { text: openingText });
      people.periods = res.periods;
      openingText = '';
      openingAdded = res.added;
    } catch {
      openingError = 'The opening balances could not be added: every line needs a person on the sheet (by name or alias), a period on the sheet and an amount of 0.00 or more with two decimals.';
    } finally {
      importingOpenings = false;
    }
  }

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    formError = '';
    const n = name.trim();
    const f = from.trim();
    const t = to.trim();
    const k = cap.trim();
    if (n === '' || /\s/.test(n)) {
      formError = 'Type a name for the period, as one word.';
      return;
    }
    if (f !== '' && !DATE.test(f)) {
      formError = 'Type the from-date as yyyy-mm-dd, or leave it blank for today.';
      return;
    }
    if (!DATE.test(t)) {
      formError = 'Type the to-date as yyyy-mm-dd.';
      return;
    }
    if (k !== '' && (!/^\d+$/.test(k) || Number(k) < 1)) {
      formError = 'Type the cap as a whole number of at least 1, or leave it blank for none.';
      return;
    }
    saving = true;
    try {
      people.periods = await postJson<Period[]>(
        `/api/sheets/${encodeURIComponent(session.sheet)}/periods`, { name: n, from: f, to: t, cap: k });
      name = '';
      from = '';
      to = '';
      cap = '';
    } catch (e) {
      formError = e instanceof HttpError && e.status === 409
        ? 'That name is taken, or the dates overlap another period.'
        : e instanceof HttpError && e.status === 400
        ? 'The from-date must be on or before the to-date, and the cap a whole number of at least 1.'
        : 'The period could not be added.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="periods">
  <h2>Periods</h2>
  <table data-testid="periods-list">
    <thead><tr><th>Name</th><th>From</th><th>To</th><th>Fiscal year</th><th>Due total</th><th>Claims</th><th>Cap</th><th>Closed</th><th>Locked</th><th></th></tr></thead>
    <tbody>
      {#each people.periods as p (p.name)}
        <tr data-testid="period-row-{p.name}">
          <td data-testid="period-name">{p.name}</td>
          <td data-testid="period-from">{p.from}</td>
          <td data-testid="period-to">{p.to}</td>
          <td data-testid="period-fy">{fiscalYear(p.from)}</td>
          <td data-testid="period-due-total">{fig(money(periodDueCents(p)))}</td>
          <td data-testid="period-claims-count">{periodClaimsCount(p)}</td>
          <td data-testid="period-cap">{fig(p.cap ?? '')}</td>
          <td data-testid="period-closed">{p.closed ? 'yes' : p.softClosed ? 'soft' : 'no'}</td>
          <td data-testid="period-locked">{p.locked ? 'yes' : 'no'}</td>
          <td>
            {#if !p.closed}
              <button type="button" data-testid="period-close" disabled={closing !== null} onclick={() => close(p)}>Close</button>
              <button type="button" data-testid="period-soft-close" disabled={closing !== null} onclick={() => close(p, true)}>Soft-close</button>
            {/if}
            <button type="button" data-testid="period-reopen" disabled={closing !== null} onclick={() => reopen(p)}>Reopen</button>
            <button type="button" data-testid="period-lock" disabled={closing !== null} onclick={() => setLocked(p, true)}>Lock</button>
            <button type="button" data-testid="period-unlock" disabled={closing !== null} onclick={() => setLocked(p, false)}>Unlock</button>
            {#if periodErrors[p.name]}<span data-testid="period-error">{periodErrors[p.name]}</span>{/if}
          </td>
        </tr>
      {/each}
    </tbody>
  </table>

  <form data-testid="period-form" onsubmit={submit}>
    <label>
      Name
      <input data-testid="period-form-name" bind:value={name} oninput={() => (formError = '')} />
    </label>
    <label>
      From (yyyy-mm-dd)
      <input data-testid="period-form-from" placeholder={session.realToday} bind:value={from} oninput={() => (formError = '')} />
    </label>
    <label>
      To (yyyy-mm-dd)
      <input data-testid="period-form-to" bind:value={to} oninput={() => (formError = '')} />
    </label>
    <label>
      Open claims per person (blank for no cap)
      <input data-testid="period-form-cap" inputmode="numeric" bind:value={cap} oninput={() => (formError = '')} />
    </label>
    <button type="submit" data-testid="period-form-submit" disabled={saving}>Add period</button>
    {#if formError}<p data-testid="period-form-error">{formError}</p>{/if}
  </form>

  <form data-testid="opening-import-form" onsubmit={importOpenings}>
    <label>
      Paste opening balances (name,period,amount per line)
      <textarea data-testid="opening-import" rows="3" bind:value={openingText} oninput={() => (openingError = '')}></textarea>
    </label>
    <button type="submit" data-testid="opening-import-submit" disabled={importingOpenings}>Add opening balances</button>
    {#if openingAdded !== null}<span>Went through <strong data-testid="opening-import-done">{openingAdded}</strong></span>{/if}
    {#if openingError}<p data-testid="opening-error">{openingError}</p>{/if}
  </form>

  <form data-testid="period-generate-form" onsubmit={generate}>
    <label>
      From (yyyy-mm-dd)
      <input data-testid="period-generate-from" placeholder={session.realToday} bind:value={genFrom} oninput={() => (genError = '')} />
    </label>
    <label>
      To (yyyy-mm-dd)
      <input data-testid="period-generate-to" bind:value={genTo} oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate" disabled={generating}>Generate monthly periods</button>
    {#if generated !== null}<span>Made <strong data-testid="period-generated">{generated}</strong></span>{/if}
    {#if genError}<p data-testid="period-generate-error">{genError}</p>{/if}
  </form>

  <form data-testid="period-generate-fy-form" onsubmit={generateFy}>
    <label>
      Fiscal year (yyyy)
      <input data-testid="period-generate-fy-year" bind:value={fyYear} oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate-fy" disabled={generating}>Generate fiscal year</button>
  </form>

  <form data-testid="rollover-form" onsubmit={rollover}>
    <label>
      Roll over fiscal year (yyyy)
      <input data-testid="rollover-year" bind:value={rolloverYear} oninput={() => (rolloverError = '')} />
    </label>
    <button type="submit" data-testid="rollover" disabled={rolling}>Roll the year over</button>
    <button type="button" data-testid="rollover-undo" disabled={rolling} onclick={undoRollover}>Undo the last rollover</button>
    {#if rolloverMade !== null}<span>Made <strong data-testid="rollover-made">{rolloverMade}</strong></span>{/if}
    {#if rolloverError}<p data-testid="rollover-error">{rolloverError}</p>{/if}
  </form>

  <form data-testid="period-generate-quarters-form" onsubmit={generateQuarters}>
    <label>
      Year (yyyy)
      <input data-testid="period-generate-quarters-year" bind:value={quarterYear} oninput={() => (genError = '')} />
    </label>
    <button type="submit" data-testid="period-generate-quarters" disabled={generating}>Generate quarters</button>
  </form>
</section>
