<script lang="ts">
  import { saveSetting, settings, validSetting } from '../settings.svelte';

  let { sheet }: { sheet: string } = $props();

  let clerkLimit = $state('');
  let error = $state('');
  let saving = $state(false);

  async function submit(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (saving) return;
    error = '';
    if (!validSetting('clerk-limit', clerkLimit)) {
      error = 'A clerk limit is an amount 0.00 or more with up to two decimals, or blank for no limit.';
      return;
    }
    saving = true;
    try {
      await saveSetting(sheet, 'clerk-limit', clerkLimit.trim());
      clerkLimit = '';
    } catch {
      error = 'Could not save the settings.';
    } finally {
      saving = false;
    }
  }
</script>

<section data-testid="settings">
  <h3>Settings</h3>
  <form data-testid="settings-form" onsubmit={submit}>
    <label>
      Clerk limit
      <span data-testid="setting-clerk-limit-current">{settings.values['clerk-limit'] ?? ''}</span>
      <input data-testid="setting-clerk-limit" inputmode="decimal" placeholder="blank: no limit"
        bind:value={clerkLimit} oninput={() => (error = '')} />
    </label>
    <button type="submit" data-testid="settings-save" disabled={saving}>Save settings</button>
    {#if error}<p data-testid="settings-error" role="alert">{error}</p>{/if}
  </form>
</section>
