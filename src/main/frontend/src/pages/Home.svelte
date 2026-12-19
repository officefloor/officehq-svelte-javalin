<script lang="ts">
  import { session } from '../state/session.svelte';
  import SignIn from '../components/SignIn.svelte';
  import UserLocale from '../components/UserLocale.svelte';
  import ColumnChooser from '../components/ColumnChooser.svelte';
  import SheetPicker from '../components/SheetPicker.svelte';
  import SheetToday from '../components/SheetToday.svelte';
  import AsOf from '../components/AsOf.svelte';
  import Preview from '../components/Preview.svelte';
  import People from '../components/People.svelte';
  import Settings from '../components/Settings.svelte';
  import Delegations from '../components/Delegations.svelte';
  import Holidays from '../components/Holidays.svelte';
  import Grades from '../components/Grades.svelte';
  import VoidReasons from '../components/VoidReasons.svelte';
  import Notes from '../components/Notes.svelte';
  import Templates from '../components/Templates.svelte';
  import AuditViewer from '../components/AuditViewer.svelte';
  import TreeSearch from '../components/TreeSearch.svelte';
  import SnapshotCompare from '../components/SnapshotCompare.svelte';
</script>

{#if !session.user}
  <SignIn />
{:else}
  <p>Signed in as <span data-testid="current-user">{session.user}</span></p>
  <UserLocale />
  <ColumnChooser />
  <SheetPicker />
  {#if session.sheet}
    <AsOf />
    <Preview />
    {#key `${session.sheet}|${session.asOf}|${session.preview}`}
      <SheetToday />
      <Settings />
      <Delegations />
      <Grades />
      <Holidays />
      <VoidReasons />
      <Notes />
      <Templates />
      <People />
      <SnapshotCompare />
      <TreeSearch />
      <AuditViewer />
    {/key}
  {/if}
{/if}
