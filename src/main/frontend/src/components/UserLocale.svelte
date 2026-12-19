<script lang="ts">
  import { onMount } from 'svelte';
  import { getLocale, saveLocale } from '../api/user';
  import { LOCALES, locale, type Locale } from '../state/locale.svelte';

  let chosen = $state<Locale>(locale.value);
  let error = $state('');

  onMount(() => {
    getLocale()
      .then((r) => {
        locale.value = r.locale;
        chosen = r.locale;
      })
      .catch(() => (error = 'Could not read your locale.'));
  });

  async function save(): Promise<void> {
    error = '';
    try {
      locale.value = (await saveLocale(chosen)).locale;
    } catch {
      error = 'Could not save your locale.';
    }
  }
</script>

<p>
  <label>
    Locale
    <select data-testid="user-locale" bind:value={chosen} onchange={() => (error = '')}>
      {#each LOCALES as l (l)}<option value={l}>{l}</option>{/each}
    </select>
  </label>
  <button type="button" data-testid="user-locale-save" onclick={save}>Save locale</button>
  in use: <span data-testid="user-locale-current">{locale.value}</span>
  {#if error}<span data-testid="user-locale-error" role="alert">{error}</span>{/if}
</p>
