<script lang="ts">
  import { settings, saveSettings, setRole, termsFor } from '../settings.svelte';
  import { GRADES, type Grade } from '../people.svelte';

  let { sheet }: { sheet: string } = $props();

  // The fields start at the values in force when the sheet is loaded (the form is made afresh for
  // each sheet loaded), so a field left untouched sends nothing.
  let limit = $state(settings.clerkLimit ?? '');
  let floor = $state(settings.floor);
  // Only the fields typed into since the last save, or showing a value other than the one in
  // force, are sent (a blank floor or terms field is left out unless typed into). A key pressed in
  // the clerk limit counts as typing into it, so clearing an already blank limit still saves it.
  let limitChanged = $state(false);
  let floorChanged = $state(false);
  let terms = $state(String(settings.terms));
  let termsChanged = $state(false);
  // Each grade's own terms; blank: the grade uses the sheet's terms.
  const ownTerms = (g: Grade): string => (settings.gradeTerms[g] === undefined ? '' : String(settings.gradeTerms[g]));
  let gradeTerms = $state<Record<Grade, string>>({ A: ownTerms('A'), B: ownTerms('B'), C: ownTerms('C') });
  let gradeTermsChanged = $state<Record<Grade, boolean>>({ A: false, B: false, C: false });
  let latePct = $state(settings.latePct);
  let latePctChanged = $state(false);
  let policyDate = $state(settings.policyDate);
  let policyDateChanged = $state(false);
  let numberingFrom = $state(settings.periodNumberingFrom);
  let numberingFromChanged = $state(false);
  let cap = $state(settings.cap);
  let capChanged = $state(false);
  let error = $state('');
  let saving = $state(false);

  let roleUser = $state('');
  let roleValue = $state('');
  let roleError = $state('');
  let savingRole = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return; // a second submit before the first has answered
    error = '';
    saving = true;
    try {
      await saveSettings(sheet, {
        clerkLimit: limitChanged || limit.trim() !== (settings.clerkLimit ?? '') ? limit : undefined,
        floor: floorChanged || (floor.trim() !== '' && floor.trim() !== settings.floor) ? floor : undefined,
        terms: termsChanged || (terms.trim() !== '' && terms.trim() !== String(settings.terms)) ? terms : undefined,
        policyDate: policyDateChanged || policyDate.trim() !== settings.policyDate ? policyDate : undefined,
        periodNumberingFrom: numberingFromChanged || numberingFrom.trim() !== settings.periodNumberingFrom ? numberingFrom : undefined,
        gradeTerms: Object.fromEntries(GRADES.map((g) => [g,
          gradeTermsChanged[g] || gradeTerms[g].trim() !== ownTerms(g) ? gradeTerms[g] : undefined])),
        cap: capChanged || cap.trim() !== settings.cap ? cap : undefined,
        latePct: latePctChanged || (latePct.trim() !== '' && latePct.trim() !== settings.latePct) ? latePct : undefined,
      });
      latePctChanged = false;
      capChanged = false;
      policyDateChanged = false;
      numberingFromChanged = false;
      limitChanged = false;
      floorChanged = false;
      termsChanged = false;
      gradeTermsChanged = { A: false, B: false, C: false };
    } catch (e) {
      error = (e as Error).message;
    } finally {
      saving = false;
    }
  }

  async function submitRole(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (savingRole) return;
    roleError = '';
    savingRole = true;
    try {
      await setRole(sheet, roleUser, roleValue);
      roleUser = '';
      roleValue = '';
    } catch (e) {
      roleError = (e as Error).message;
    } finally {
      savingRole = false;
    }
  }
</script>

<section data-testid="settings">
  <h2>Settings</h2>
  <form data-testid="settings-form" onsubmit={submit}>
    <label>
      Clerk limit
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="blank: no limit" bind:value={limit} oninput={() => { error = ''; limitChanged = true; }} onkeydown={() => { error = ''; limitChanged = true; }} />
    </label>
    <label>
      Floor
      <input data-testid="setting-floor" inputmode="decimal" placeholder="least live due" bind:value={floor} oninput={() => { error = ''; floorChanged = true; }} />
    </label>
    <label>
      Terms (days)
      <input data-testid="setting-terms" inputmode="numeric" placeholder="days to due-by" bind:value={terms} oninput={() => { error = ''; termsChanged = true; }} />
    </label>
    {#each GRADES as g (g)}
      <label>
        Terms for grade {g} (days)
        <input data-testid="setting-terms-{g}" inputmode="numeric" placeholder="blank: the sheet's terms" bind:value={gradeTerms[g]} oninput={() => { error = ''; gradeTermsChanged[g] = true; }} onkeydown={() => { error = ''; gradeTermsChanged[g] = true; }} />
      </label>
    {/each}
    <label>
      Late percent
      <input data-testid="setting-late-pct" inputmode="decimal" placeholder="per 30 days overdue" bind:value={latePct} oninput={() => { error = ''; latePctChanged = true; }} />
    </label>
    <label>
      Policy date
      <input data-testid="setting-policy-date" placeholder="blank: the sheet's today" bind:value={policyDate} oninput={() => { error = ''; policyDateChanged = true; }} onkeydown={() => { error = ''; policyDateChanged = true; }} />
    </label>
    <label>
      Period numbering from
      <input data-testid="setting-period-numbering-from" placeholder="blank: off" bind:value={numberingFrom} oninput={() => { error = ''; numberingFromChanged = true; }} onkeydown={() => { error = ''; numberingFromChanged = true; }} />
    </label>
    <label>
      Cap
      <input data-testid="setting-cap" inputmode="decimal" placeholder="blank: none" bind:value={cap} oninput={() => { error = ''; capChanged = true; }} onkeydown={() => { error = ''; capChanged = true; }} />
    </label>
    <button type="submit" data-testid="settings-save" disabled={saving}>Save</button>
    {#if error}<p role="alert" data-testid="settings-error">{error}</p>{/if}
  </form>
  <p>Clerk limit in force: <span data-testid="setting-clerk-limit-current">{settings.clerkLimit ?? ''}</span></p>
  <p>Floor in force: <span data-testid="setting-floor-current">{settings.floor}</span></p>
  <p>Terms in force: <span data-testid="setting-terms-current">{settings.terms}</span> days</p>
  {#each GRADES as g (g)}
    <p>Terms in force for grade {g}: <span data-testid="setting-terms-{g}-current">{termsFor(g)}</span> days{settings.gradeTerms[g] === undefined ? " (the sheet's)" : ''}</p>
  {/each}
  <p>Late percent in force: <span data-testid="setting-late-pct-current">{settings.latePct}</span>% per 30 days overdue</p>
  <p>Policy date in force: <span data-testid="setting-policy-date-current">{settings.policyDate}</span> (blank: the sheet's today; a claim dated before it rounds half up, on or after it half to even)</p>

  <p>Period numbering from: <span data-testid="setting-period-numbering-from-current">{settings.periodNumberingFrom}</span> (blank: off; on or after it, a claim opened is numbered within its period, or X-n in no period)</p>

  <p>Cap in force: <span data-testid="setting-cap-current">{settings.cap}</span> (blank: none; a person's due-total is at most it)</p>

  <h3>Roles</h3>
  <form data-testid="role-form" onsubmit={submitRole}>
    <label>User <input data-testid="role-form-user" bind:value={roleUser} oninput={() => (roleError = '')} /></label>
    <label>
      Role
      <input data-testid="role-form-role" list="role-options" placeholder="clerk or steward" bind:value={roleValue} oninput={() => (roleError = '')} />
      <datalist id="role-options"><option value="clerk"></option><option value="steward"></option></datalist>
    </label>
    <button type="submit" data-testid="role-form-submit" disabled={savingRole}>Set role</button>
    {#if roleError}<p role="alert" data-testid="role-form-error">{roleError}</p>{/if}
  </form>
  <ul data-testid="role-list">
    {#each settings.roles as r (r.user)}
      <li data-testid="role-row-{r.user}"><span data-testid="role-user">{r.user}</span>: <span data-testid="role-value">{r.role}</span></li>
    {/each}
  </ul>
  <p>Anyone not listed is a clerk.</p>
</section>
