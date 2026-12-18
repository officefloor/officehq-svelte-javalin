<script lang="ts">
  import { session } from '../state/session.svelte';
  import SignIn from '../components/SignIn.svelte';
  import SheetPicker from '../components/SheetPicker.svelte';
  import SheetToday from '../components/SheetToday.svelte';
</script>

{#if !session.user}
  <SignIn />
{:else}
  <p>Signed in as <span data-testid="current-user">{session.user}</span></p>
  <SheetPicker />
  {#if session.sheet}
    {#key session.sheet}
      <SheetToday />
      <p data-testid="home-empty">Nothing here yet.</p>
    {/key}
  {/if}
{/if}
