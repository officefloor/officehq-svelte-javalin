// The active sheet's claim templates, shared across the app: each person's row offers them.
//
//   import { templates } from './state/templates.svelte';
//   templates.list   // the templates, in the order first saved; set whenever they are read or saved

import type { Template } from '../api/templates';

export const templates = $state<{ list: Template[] }>({ list: [] });
