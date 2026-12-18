<script lang="ts">
  import { session } from '../state/session.svelte';
  import SignIn from '../components/SignIn.svelte';
  import SheetPicker from '../components/SheetPicker.svelte';
  import SheetToday from '../components/SheetToday.svelte';
  import People from '../components/People.svelte';
  import Settings from '../components/Settings.svelte';
  import Delegations from '../components/Delegations.svelte';
</script>

{#if !session.user}
  <SignIn />
{:else}
  <p>Signed in as <span data-testid="current-user">{session.user}</span></p>
  <SheetPicker />
  {#if session.sheet}
    {#key session.sheet}
      <SheetToday />
      <Settings />
      <Delegations />
      <People />
    {/key}
  {/if}
{/if}
